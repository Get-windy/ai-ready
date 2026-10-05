package cn.aiedge.common.log;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;

/**
 * MDC 跨线程传递装饰器（全仓唯一实现）。
 *
 * <p><b>解决的问题</b>：{@code RequestLoggingFilter} 把 traceId/spanId/requestId/clientIp 写进
 * 请求线程的 MDC，但 MDC 基于 ThreadLocal —— 一旦任务被 {@code @Async} 提交到别的线程，
 * 工作线程读不到这些字段，一次用户操作触发的异步链路就拼不回一条线。</p>
 *
 * <p><b>做法</b>：在<b>提交线程</b>上抓取 MDC 快照（此刻还没进工作线程，这是唯一的取样时机），
 * 在工作线程执行前套用，执行后<b>恢复工作线程原状态</b>。</p>
 *
 * <p><b>线程池泄漏（本改动最容易犯的错）</b>：工作线程会被线程池反复复用。若执行完只清不还原，
 * 本次任务的 traceId 就会留在池里，被下一个任务读到 —— 表现为「另一个请求的日志里出现了别人的
 * traceId」，比没有 traceId 更糟。因此 finally 里不是简单 {@code MDC.clear()}，而是还原执行前的
 * 快照：提交方没有 MDC 时（异步任务由启动流程/定时任务触发）就清空，确保不把旧值带进下一个任务。</p>
 *
 * <p><b>注意</b>：此处只传播链路标识，<b>不</b>新增 userId/tenantId 等任何身份字段（匿名上报要求）。</p>
 *
 * @author AI-Ready Team
 * @since 1.0.0
 */
public class MdcTaskDecorator implements TaskDecorator {

    /** 无状态，全仓共享一个实例即可 */
    public static final MdcTaskDecorator INSTANCE = new MdcTaskDecorator();

    @Override
    public Runnable decorate(Runnable runnable) {
        // 必须在提交线程取快照：进入工作线程后 MDC 已丢失
        Map<String, String> submitterContext = MDC.getCopyOfContextMap();
        return () -> {
            // 工作线程执行前的现场（通常为空，但线程池复用时不保证）
            Map<String, String> previousContext = MDC.getCopyOfContextMap();
            applyContext(submitterContext);
            try {
                runnable.run();
            } finally {
                // 还原而不是仅清空：避免 traceId 泄漏给同一线程上的下一个任务（含 CallerRunsPolicy 在调用线程执行的情况）
                applyContext(previousContext);
            }
        };
    }

    /**
     * 用给定快照替换当前线程的 MDC；快照为 null 表示提交线程本就没有上下文，此时清空。
     */
    private static void applyContext(Map<String, String> context) {
        if (context != null) {
            MDC.setContextMap(context);
        } else {
            MDC.clear();
        }
    }
}
