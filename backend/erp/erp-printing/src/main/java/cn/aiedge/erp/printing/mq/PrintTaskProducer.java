package cn.aiedge.erp.printing.mq;

import cn.aiedge.erp.printing.config.PrintingRabbitConfig;
import cn.aiedge.erp.printing.entity.v2.SysPrintTask;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/**
 * 打印任务消息生产者
 * 向指定客户端推送打印任务
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PrintTaskProducer {

    private final RabbitTemplate rabbitTemplate;

    /**
     * 向指定客户端推送打印任务
     * 自动声明客户端队列（防止客户端首次上线前队列不存在）
     *
     * @return true 表示消息已交给 broker；false 表示 MQ 不可用或发送失败，
     *         调用方必须据此把任务标记为失败，而不是当作已分派。
     */
    public boolean sendTaskToClient(SysPrintTask task, Long clientId) {
        String routingKey = PrintingRabbitConfig.ROUTING_KEY_TASK_PREFIX + clientId;
        try {
            rabbitTemplate.convertAndSend(
                    PrintingRabbitConfig.EXCHANGE_PRINT,
                    routingKey,
                    task);
            log.info("MQ推送任务成功: taskCode={}, clientId={}, routingKey={}",
                    task.getTaskCode(), clientId, routingKey);
            return true;
        } catch (AmqpException e) {
            // RabbitMQ 未启动/连接被拒：这是可预期的外部依赖故障，
            // 每次调度都打完整堆栈只会把日志刷满，只留一行简短原因，堆栈降到 debug。
            log.warn("MQ推送任务失败: taskCode={}, clientId={}, 原因={}",
                    task.getTaskCode(), clientId, briefReason(e));
            log.debug("MQ推送任务失败详情: taskCode={}, clientId={}", task.getTaskCode(), clientId, e);
            return false;
        } catch (Exception e) {
            log.warn("MQ推送任务失败(未知异常): taskCode={}, clientId={}, 原因={}",
                    task.getTaskCode(), clientId, briefReason(e));
            log.debug("MQ推送任务失败详情: taskCode={}, clientId={}", task.getTaskCode(), clientId, e);
            return false;
        }
    }

    /** 取异常的最内层消息，避免把整条链路拼到日志里 */
    private String briefReason(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        if (msg == null || msg.isBlank()) {
            msg = root.getClass().getSimpleName();
        }
        // 单行化 + 截断，防止某些驱动把整段连接信息塞进消息
        msg = msg.replace('\n', ' ').replace('\r', ' ');
        return msg.length() > 200 ? msg.substring(0, 200) : msg;
    }

    /**
     * 广播任务状态变更
     */
    public void sendStatusUpdate(Long taskId, String status, String clientId) {
        try {
            rabbitTemplate.convertAndSend(
                    PrintingRabbitConfig.EXCHANGE_PRINT,
                    PrintingRabbitConfig.ROUTING_KEY_STATUS,
                    new StatusMessage(taskId, status, clientId));
        } catch (Exception e) {
            log.error("MQ推送状态失败: taskId={}", taskId, e);
        }
    }

    public record StatusMessage(Long taskId, String status, String clientId) {}
}
