package cn.aiedge.dms.event.service;

import cn.aiedge.dms.event.entity.DmsEventOutbox;
import cn.aiedge.dms.event.mapper.DmsEventOutboxMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 事件集成服务
 *
 * 基于发件箱模式提供可靠的事件发布、异步发送和失败重试机制。
 *
 * <p><b>2026 重构说明（扫描与单条处理分离）：</b></p>
 * <ul>
 *   <li>本类只负责「扫描 + 循环」，<b>不再挂 {@code @Transactional}</b>：
 *       整批一个事务会把单条失败扩散成整批回滚。</li>
 *   <li>单条事件的发送与状态更新由 {@link EventOutboxProcessor} 完成，其方法为
 *       {@code REQUIRES_NEW}，每条事件一个独立事务，互不影响。</li>
 *   <li><b>不再使用 {@code @Async}</b>：原先 {@code @Async} + {@code void} 的组合会让异常
 *       随 Future 一起被丢弃（异常不可观测），也不便于「不重叠执行」的判断。
 *       现在改为纯粹由 {@code @Scheduled} 在自己的调度线程里执行，
 *       配合 {@link #running} 这个 {@link AtomicBoolean} 闸门保证单实例内不重叠：
 *       上一轮还没跑完时，本轮直接跳过（对外仍是 10 秒固定频率的触发）。
 *       单条事件的网络阻塞只会拖长本轮，不会堆积线程；异常全部就地 {@code log.error}
 *       并写入 {@code last_error}，可观测。</li>
 *   <li>{@code @Scheduled} 的 tick 很快返回（闸门 + 异步 I/O 已收敛到 processor 内部），
 *       因此不需要额外线程池。</li>
 * </ul>
 *
 * @author AI-Ready Team
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EventService {

    private final DmsEventOutboxMapper eventOutboxMapper;
    private final EventOutboxProcessor eventOutboxProcessor;

    /** 单实例内的重入闸门：保证待发送事件的扫描循环不与上一轮重叠 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    /** 单实例内的手动重试闸门：避免重复点击管理接口时重复发送 */
    private final AtomicBoolean retrying = new AtomicBoolean(false);

    /**
     * 发布事件
     *
     * 将事件写入发件箱，初始状态为待发送。
     *
     * @param eventType 事件类型
     * @param target    目标系统标识
     * @param payload   事件载荷（JSON字符串）
     * @return 发件箱记录ID
     */
    @Transactional(rollbackFor = Exception.class)
    public Long publishEvent(String eventType, String target, String payload) {
        DmsEventOutbox outbox = new DmsEventOutbox();
        outbox.setTraceId(UUID.randomUUID().toString().replace("-", ""));
        outbox.setEventType(eventType);
        outbox.setSource("DMS");
        outbox.setTarget(target);
        outbox.setPayload(payload);
        outbox.setStatus(0);
        outbox.setRetryCount(0);
        eventOutboxMapper.insert(outbox);

        log.info("事件已发布, traceId={}, eventType={}, target={}", outbox.getTraceId(), eventType, target);
        return outbox.getId();
    }

    /**
     * 定时处理待发送事件
     *
     * 每10秒扫描一次待发送事件，通过HTTP POST发送到目标系统。
     * 每条事件交给 {@link EventOutboxProcessor#processSingle} 独立事务处理。
     */
    @Scheduled(fixedRate = 10000)
    public void processPendingEvents() {
        if (!running.compareAndSet(false, true)) {
            log.warn("上一轮待发送事件处理尚未结束, 本轮跳过");
            return;
        }

        try {
            List<DmsEventOutbox> pendingEvents = eventOutboxMapper.findPendingEvents();
            if (pendingEvents.isEmpty()) {
                return;
            }

            log.info("处理待发送事件, 数量={}", pendingEvents.size());

            int success = 0;
            int failed = 0;
            for (DmsEventOutbox event : pendingEvents) {
                if (eventOutboxProcessor.processSingle(event)) {
                    success++;
                } else {
                    failed++;
                }
            }

            if (failed > 0) {
                log.warn("待发送事件处理完成, 成功={}, 失败={}", success, failed);
            } else {
                log.info("待发送事件处理完成, 成功={}, 失败={}", success, failed);
            }
        } catch (Exception e) {
            // 扫描阶段（数据库）异常：打完日志吞掉，避免调度线程因异常被取消
            log.error("待发送事件扫描/处理异常, error={}", e.getMessage(), e);
        } finally {
            running.set(false);
        }
    }

    /**
     * 重试失败事件
     *
     * 每条事件同样交给 {@link EventOutboxProcessor#processSingle} 独立事务处理。
     */
    public void retryFailedEvents() {
        if (!retrying.compareAndSet(false, true)) {
            log.warn("上一轮失败事件重试尚未结束, 本次跳过");
            return;
        }

        try {
            List<DmsEventOutbox> failedEvents = eventOutboxMapper.selectList(
                    new LambdaQueryWrapper<DmsEventOutbox>()
                            .eq(DmsEventOutbox::getStatus, 2)
            );

            log.info("重试失败事件, 数量={}", failedEvents.size());

            int success = 0;
            int failed = 0;
            for (DmsEventOutbox event : failedEvents) {
                if (eventOutboxProcessor.processSingle(event)) {
                    success++;
                } else {
                    failed++;
                }
            }

            log.info("失败事件重试完成, 成功={}, 失败={}", success, failed);
        } catch (Exception e) {
            log.error("失败事件重试异常, error={}", e.getMessage(), e);
        } finally {
            retrying.set(false);
        }
    }

    /**
     * 完成事件（标记为已发送）
     *
     * @param id 事件ID
     */
    public void completeEvent(Long id) {
        eventOutboxProcessor.markSuccess(id);
    }

    /**
     * 事件发送失败处理
     *
     * 增加重试次数，设置下次重试时间。
     * 超过3次重试后保持失败状态不再自动重试。
     *
     * @param id    事件ID
     * @param error 错误信息
     */
    public void failEvent(Long id, String error) {
        eventOutboxProcessor.markFailure(id, error);
    }

    /**
     * 构造目标系统URL（委托给 processor，保持原有调用面）
     *
     * @param target    目标系统标识
     * @param eventType 事件类型
     * @return 完整URL
     */
    public String buildTargetUrl(String target, String eventType) {
        return eventOutboxProcessor.buildTargetUrl(target, eventType);
    }

    /**
     * 手动触发一次失败事件重试（供管理接口使用）
     *
     * @return 实际处理的事件条数
     */
    public int retryFailedEventsNow() {
        List<DmsEventOutbox> failedEvents = eventOutboxMapper.selectList(
                new LambdaQueryWrapper<DmsEventOutbox>()
                        .eq(DmsEventOutbox::getStatus, 2)
                        .and(w -> w.isNull(DmsEventOutbox::getNextRetryTime)
                                .or()
                                .le(DmsEventOutbox::getNextRetryTime, LocalDateTime.now()))
        );

        for (DmsEventOutbox event : failedEvents) {
            eventOutboxProcessor.processSingle(event);
        }
        return failedEvents.size();
    }
}
