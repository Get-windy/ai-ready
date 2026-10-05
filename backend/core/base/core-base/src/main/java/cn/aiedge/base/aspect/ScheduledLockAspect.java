package cn.aiedge.base.aspect;

import cn.aiedge.common.lock.DistributedLock;
import cn.aiedge.common.lock.DistributedLockFactory;
import cn.aiedge.common.log.LogContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 定时任务多实例互斥切面。
 *
 * <p><b>解决的问题</b>：{@code @Scheduled} 由每个实例各自的调度器驱动，
 * 多副本部署时同一时刻所有实例都会执行同一个任务 —— 对「扫描待办并处理」这类任务
 * 就是重复派发、重复发消息、重复统计。全仓 20 个 {@code @Scheduled} 里，
 * 此前只有少数几个（走 {@code JobHandler} 表的那些）自己加了 Redis 锁。</p>
 *
 * <p><b>为什么用切面而不是逐个改</b>：定时任务的语义本就是「到这个时间点执行一次」，
 * 而不是「每个实例各执行一次」。统一在切面上加锁，既一次覆盖全部任务，
 * 也避免以后新增 {@code @Scheduled} 时再漏加。</p>
 *
 * <p><b>降级策略</b>：拿不到 RedisTemplate、或加锁过程抛异常（Redis 不可用）时
 * <b>放行执行</b>，退化为「各实例都跑」的原行为。宁可重复，也不能因为锁服务故障让
 * 所有定时任务集体停摆。</p>
 *
 * <p><b>租约</b>：{@value #LEASE_MS} 毫秒。设得比任何单个任务的预期耗时都长，
 * 避免任务尚未结束锁就过期、另一实例随即并发进入；实例崩溃时锁到期自动释放。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Aspect
@Component
@RequiredArgsConstructor
public class ScheduledLockAspect {

    /** 锁租约（毫秒）：30 分钟，覆盖现有最长的定时任务，崩溃后也能自动过期 */
    private static final long LEASE_MS = 30 * 60 * 1000L;

    /**
     * 用 ObjectProvider 而非直接注入：部分模块（如单元测试、无 Redis 的精简启动）
     * 可能没有 RedisTemplate bean，缺了也不该让整个上下文起不来。
     */
    private final ObjectProvider<RedisTemplate<String, Object>> redisTemplateProvider;

    @Around("@annotation(org.springframework.scheduling.annotation.Scheduled)")
    public Object aroundScheduled(ProceedingJoinPoint pjp) throws Throwable {
        // 定时任务没有上游请求：每轮生成全新 traceId（不能沿用调度线程上残留的 MDC，否则多轮日志串线），
        // 并以 module=scheduler / action=类#方法 标注来源，使本轮任务及其派生的 @Async 子任务的日志归拢到一条线上。
        LogContext.beginScheduledTrace(pjp.getSignature().getDeclaringTypeName(),
                pjp.getSignature().getName());
        try {
            RedisTemplate<String, Object> redisTemplate = redisTemplateProvider.getIfAvailable();
            if (redisTemplate == null) {
                return pjp.proceed();
            }

            String key = "scheduled:lock:" + pjp.getSignature().getDeclaringTypeName()
                    + "#" + pjp.getSignature().getName();

            DistributedLock lock;
            try {
                lock = DistributedLockFactory.createRedisLock(redisTemplate, key, LEASE_MS);
            } catch (Exception e) {
                log.warn("[定时互斥] 创建锁失败，本次直接执行: {}", key, e);
                return pjp.proceed();
            }

            boolean acquired;
            try {
                acquired = lock.tryLock();
            } catch (Exception e) {
                // Redis 不可用：退化为「各实例都执行」，而不是全体停摆
                log.warn("[定时互斥] 获取锁失败（Redis 不可用？），本次直接执行: {}", key, e);
                return pjp.proceed();
            }

            if (!acquired) {
                // 集群下这是正常现象，按 debug 记录，避免每轮重叠都刷一条告警
                log.debug("[定时互斥] 另一实例正在执行 {}，本轮跳过", key);
                return null;
            }

            try {
                return pjp.proceed();
            } finally {
                try {
                    lock.unlock();
                } catch (Exception e) {
                    // 释放失败不影响本次结果：锁会在租约到期后自动失效
                    log.warn("[定时互斥] 释放锁失败（将由租约自动过期）: {}", key, e);
                }
            }
        } finally {
            // 调度线程由线程池复用：必须清理，否则本轮 traceId 会泄漏给同一线程上的下一轮任务。
            // 注意与 MdcTaskDecorator 的区别：这里是调度线程的「任务边界」，直接清空即可（不存在需要还原的上游上下文）。
            LogContext.clear();
        }
    }
}
