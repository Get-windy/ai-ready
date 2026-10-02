package cn.aiedge.workflow.engine;

import cn.aiedge.workflow.mapper.WorkflowInstanceMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * 工作流超时扫描调度器
 *
 * <p>为 {@link WorkflowEngineImpl#triggerEvent} 的 {@code timeout} 事件提供**自动触发入口**：
 * 周期扫描「存在已超过节点时限待办」的在途实例，逐个触发超时事件（落工作流操作记录 +
 * 站内信提醒处理人，见 {@code WorkflowEngineImpl#handleTimeoutEvent}）。</p>
 *
 * <p>在此之前 {@code triggerEvent} 全仓无调用方，超时/催办 handler 是够不着的 log 壳；
 * 本类与 {@code WorkflowController#remindTask}（人工催办）是这两个事件的真实入口。</p>
 *
 * <p>调度沿用 core-api 既有的 {@code @EnableScheduling}（{@code SchedulerConfig}），
 * 与 {@code ApprovalCallbackDispatcher} 的 {@code @Scheduled} 同一套机制，未新引入调度框架。
 * 间隔可通过 {@code aiedge.workflow.timeout-scan-interval-ms} 调整（默认 10 分钟）。</p>
 *
 * <p>异常一律记 error 不抛出，避免调度线程因单次失败被静默取消。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkflowTimeoutScheduler {

    private final WorkflowInstanceMapper instanceMapper;
    private final WorkflowEngine workflowEngine;

    @Scheduled(fixedDelayString = "${aiedge.workflow.timeout-scan-interval-ms:600000}",
            initialDelayString = "${aiedge.workflow.timeout-scan-initial-delay-ms:60000}")
    public void scanOverdueTasks() {
        try {
            List<Long> instanceIds = instanceMapper.selectOverdueInstanceIds();
            if (instanceIds == null || instanceIds.isEmpty()) {
                return;
            }
            for (Long instanceId : instanceIds) {
                try {
                    workflowEngine.triggerEvent(String.valueOf(instanceId), "timeout", Collections.emptyMap());
                } catch (Exception e) {
                    log.error("超时事件处理失败: instanceId={}", instanceId, e);
                }
            }
            log.info("工作流超时扫描完成: 命中实例数={}", instanceIds.size());
        } catch (Exception e) {
            log.error("工作流超时扫描失败", e);
        }
    }
}
