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
                if (!canRetry(task)) {
                    continue;
                }
                if ("FAILED".equals(task.getStatus())) {
                    int retry = task.getRetryCount() == null ? 0 : task.getRetryCount();
                    task.setRetryCount(retry + 1);
                    log.info("打印任务自动重试: taskCode={}, retry={}/{}",
                            task.getTaskCode(), retry + 1, task.getMaxRetry());
                }
                task.setStatus("QUEUED");
                task.setErrorMessage(null);
                task.setResultLog((task.getResultLog() != null ? task.getResultLog() : "")
                        + "\n[重试] 调度器重新派发");
                taskMapper.updateById(task);

                // 复用既有执行链：锁被占则再次置 QUEUED，下一轮调度继续
                chainExecutorService.executeStep(task.getTaskId());
            } catch (Exception e) {
                log.warn("打印任务重试失败: taskId={}, taskCode={}",
                        task.getTaskId(), task.getTaskCode(), e);
            }
        }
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
        if ("QUEUED".equals(task.getStatus())) {
            return true;
        }
        int retry = task.getRetryCount() == null ? 0 : task.getRetryCount();
        int maxRetry = task.getMaxRetry() == null ? 3 : task.getMaxRetry();
        return retry < maxRetry;
    }
}
