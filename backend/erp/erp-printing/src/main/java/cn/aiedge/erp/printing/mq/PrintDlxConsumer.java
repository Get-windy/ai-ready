package cn.aiedge.erp.printing.mq;

import cn.aiedge.erp.printing.config.PrintingRabbitConfig;
import cn.aiedge.erp.printing.entity.v2.SysPrintTask;
import cn.aiedge.erp.printing.mapper.SysPrintTaskMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 打印死信队列消费者。
 *
 * <p>任务消息进入死信通常意味着客户端队列不可投递（队列删除/路由丢失/消费异常）。
 * 之前死信队列只声明、无人消费 —— 消息会一直堆着，任务状态停在原处。
 * 这里把对应任务标记为 FAILED，交给 {@code PrintTaskRetryScheduler} 在重试次数内重新派发。</p>
 *
 * <p>刻意用 {@link Message} 而不是直接反序列化成实体：消息格式异常时只记日志，
 * 不会因为反序列化失败而无限 requeue。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "print.dlx.consumer.enabled", havingValue = "true", matchIfMissing = true)
public class PrintDlxConsumer {

    private static final List<String> FINAL_STATES = List.of("COMPLETED", "CANCELLED");

    private final SysPrintTaskMapper taskMapper;
    private final ObjectMapper objectMapper;

    @RabbitListener(queues = PrintingRabbitConfig.DLX_QUEUE)
    public void onDeadLetter(Message message) {
        Long taskId = null;
        try {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(body, Map.class);
            taskId = asLong(payload.get("taskId"));
            if (taskId == null) {
                log.warn("死信消息缺少 taskId，已忽略: body={}", abbreviate(body));
                return;
            }

            SysPrintTask task = taskMapper.selectById(taskId);
            if (task == null) {
                log.warn("死信消息对应的打印任务不存在: taskId={}", taskId);
                return;
            }
            if (FINAL_STATES.contains(task.getStatus())) {
                return;
            }

            task.setStatus("FAILED");
            task.setErrorMessage("消息进入死信队列（客户端队列不可投递）");
            task.setCompleteTime(LocalDateTime.now());
            task.setResultLog((task.getResultLog() != null ? task.getResultLog() : "")
                    + "\n[死信] 消息投递失败，等待重试调度");
            taskMapper.updateById(task);

            log.warn("打印任务进入死信，已标记失败待重试: taskId={}, taskCode={}", taskId, task.getTaskCode());
        } catch (Exception e) {
            log.error("处理打印死信消息失败: taskId={}", taskId, e);
        }
    }

    private Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignore) {
                return null;
            }
        }
        return null;
    }

    private String abbreviate(String text) {
        return text.length() <= 200 ? text : text.substring(0, 200) + "...";
    }
}
