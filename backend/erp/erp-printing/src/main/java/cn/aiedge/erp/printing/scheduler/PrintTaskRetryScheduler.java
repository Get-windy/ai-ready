package cn.aiedge.erp.printing.scheduler;

import cn.aiedge.common.cache.RedisCache;
import cn.aiedge.erp.printing.entity.v2.SysPrintTask;
import cn.aiedge.erp.printing.mapper.SysPrintTaskMapper;
import cn.aiedge.erp.printing.service.ChainExecutorService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 打印任务重试调度器。
 *
 * <p>解决两条「任务停在中间态没人管」的路径：</p>
 * <ul>
 *   <li><b>QUEUED</b>：客户端正在处理别的任务，本次派发被跳过。原实现把状态置为
 *       QUEUED 后不再有人触发 —— 锁释放了任务也不会自己跑。</li>
 *   <li><b>FAILED</b>：客户端打印失败（缺纸/打印机离线等）。失败任务在
 *       {@code retryCount < maxRetry} 时自动重新派发，超过次数保持 FAILED 并留痕。</li>
 * </ul>
 *
 * <p>只扫描超过 30 秒没有更新的任务，避免和正常的「派发 → 客户端取任务」抢跑；
 * 多实例用 Redis 锁保证同一时刻只有一个节点在执行。</p>
 *
 * <p><b>重试计数的唯一累加点</b>：每次「重新派发」都先把 retryCount +1 再交给执行链；
 * PRINTING 超时同样计入。这样做的好处是：MQ 不可用时任务在 dispatch 阶段就变 FAILED，
 * 调度器下一轮再 +1，累计到 maxRetry 后任务保持 FAILED 不再被扫到（无限重试的根因
 * 正是旧实现对 PRINTING 不计数，重派回 PRINTING 又超时，retryCount 永远是 0）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "print.scheduler.retry.enabled", havingValue = "true", matchIfMissing = true)
public class PrintTaskRetryScheduler {

    private final SysPrintTaskMapper taskMapper;
    private final ChainExecutorService chainExecutorService;
    private final RedisCache redisCache;

    /** 每批最多处理的任务数 */
    private static final int MAX_BATCH_SIZE = 50;
    /** QUEUED / FAILED 任务 30 秒没有状态更新才视为停滞 */
    private static final long STALE_SECONDS = 30;
    /** PRINTING 任务超过 10 分钟没有状态更新才视为客户端失联（正常打印不应这么久） */
    private static final long PRINTING_STALE_MINUTES = 10;
    /** 调度器分布式锁（同一时刻只允许一个实例扫描） */
    private static final String LOCK_KEY = "print:task:retry:lock";
    /** 「打印服务未连接」失败标记：由 ChainExecutorServiceImpl 在 MQ 分派失败时写入 errorMessage */
    private static final String MQ_UNAVAILABLE_MARK = "打印服务未连接（RabbitMQ 不可用），任务未分派";

    @Scheduled(fixedDelay = 30_000)
    public void retryStaleTasks() {
        boolean locked = redisCache.setIfAbsent(LOCK_KEY, "1", 25, TimeUnit.SECONDS);
        if (!locked) {
            return;
        }
        try {
            doRetry();
        } catch (Exception e) {
            log.error("打印任务重试调度失败", e);
        }
    }

    private void doRetry() {
        LocalDateTime now = LocalDateTime.now();
        List<SysPrintTask> tasks = new java.util.ArrayList<>();
        tasks.addAll(selectStale("QUEUED", "FAILED", now.minusSeconds(STALE_SECONDS)));
        // 客户端进程崩溃/断网时任务会停在 PRINTING，没人上报终态；超时后重新派发
        tasks.addAll(selectStale("PRINTING", null, now.minusMinutes(PRINTING_STALE_MINUTES)));

        for (SysPrintTask task : tasks) {
            try {
                int retry = task.getRetryCount() == null ? 0 : task.getRetryCount();
                int maxRetry = task.getMaxRetry() == null ? 3 : task.getMaxRetry();

                // 已经用满重试次数：置 FAILED 并跳过，不再无限重派
                if (retry >= maxRetry) {
                    if (!"FAILED".equals(task.getStatus())) {
                        log.warn("打印任务重试次数已用尽，置 FAILED: taskCode={}, retry={}/{}",
                                task.getTaskCode(), retry, maxRetry);
                        task.setStatus("FAILED");
                        task.setCompleteTime(now);
                        task.setErrorMessage(maxRetryError(task));
                        task.setResultLog(withLog(task, "[放弃] 重试次数已用尽（" + retry + "/" + maxRetry + "），不再自动重派"));
                        taskMapper.updateById(task);
                    }
                    continue;
                }

                if (!canRetry(task)) {
                    continue;
                }

                // PRINTING 超时重新派发同样计入重试次数 —— 否则每次重派都回到 PRINTING，
                // 再超时再重派，retryCount 永远是 0，任务无限循环。
                // FAILED 的重派同样计入，口径统一为「每次重新派发算一次重试」。
                task.setRetryCount(retry + 1);
                log.info("打印任务自动重试: taskCode={}, status={}, retry={}/{}",
                        task.getTaskCode(), task.getStatus(), retry + 1, maxRetry);

                task.setStatus("QUEUED");
                task.setErrorMessage(null);
                task.setCompleteTime(null);
                task.setResultLog(withLog(task, "\n[重试] 调度器重新派发"));
                taskMapper.updateById(task);

                // 复用既有执行链：锁被占则再次置 QUEUED，下一轮调度继续
                chainExecutorService.executeStep(task.getTaskId());
            } catch (Exception e) {
                log.warn("打印任务重试失败: taskId={}, taskCode={}",
                        task.getTaskId(), task.getTaskCode(), e);
            }
        }
    }

    private String withLog(SysPrintTask task, String append) {
        return (task.getResultLog() != null ? task.getResultLog() : "") + append;
    }

    private String maxRetryError(SysPrintTask task) {
        if (MQ_UNAVAILABLE_MARK.equals(task.getErrorMessage())) {
            return MQ_UNAVAILABLE_MARK;
        }
        String err = task.getErrorMessage();
        return (err == null || err.isBlank())
                ? "重试次数已用尽（" + task.getRetryCount() + "/" + task.getMaxRetry() + "）"
                : err;
    }

    private List<SysPrintTask> selectStale(String status, String extraStatus, LocalDateTime before) {
        return taskMapper.selectList(new LambdaQueryWrapper<SysPrintTask>()
                .in(SysPrintTask::getStatus, extraStatus == null ? List.of(status) : List.of(status, extraStatus))
                .lt(SysPrintTask::getUpdatedAt, before)
                .orderByAsc(SysPrintTask::getPriority)
                .orderByAsc(SysPrintTask::getCreatedAt)
                .last("LIMIT " + MAX_BATCH_SIZE));
    }

    private boolean canRetry(SysPrintTask task) {
        // QUEUED 是正常等待态（客户端正在处理别的任务），允许重派
        if ("QUEUED".equals(task.getStatus())) {
            return true;
        }
        int retry = task.getRetryCount() == null ? 0 : task.getRetryCount();
        int maxRetry = task.getMaxRetry() == null ? 3 : task.getMaxRetry();
        return retry < maxRetry;
    }
}
