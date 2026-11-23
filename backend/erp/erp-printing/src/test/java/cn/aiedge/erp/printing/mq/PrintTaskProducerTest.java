package cn.aiedge.erp.printing.mq;

import cn.aiedge.erp.printing.config.PrintingRabbitConfig;
import cn.aiedge.erp.printing.entity.v2.SysPrintTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.net.ConnectException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * PrintTaskProducer 单测。
 *
 * <p>核心约定：MQ 不可用时 sendTaskToClient 必须返回 false 而不是抛异常，
 * 让调用方能把任务落 FAILED —— 这正是「失败被吞、任务假死在 PRINTING」的修复点。</p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("打印任务 MQ 生产者测试")
class PrintTaskProducerTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    private PrintTaskProducer producer;

    @BeforeEach
    void setUp() {
        producer = new PrintTaskProducer(rabbitTemplate);
    }

    private SysPrintTask buildTask() {
        SysPrintTask task = new SysPrintTask();
        task.setTaskId(1L);
        task.setTaskCode("PT-TEST-PDF");
        return task;
    }

    @Test
    @DisplayName("发送成功 - 返回 true")
    void testSendSuccess() {
        boolean result = producer.sendTaskToClient(buildTask(), 3L);

        assertTrue(result);
        verify(rabbitTemplate).convertAndSend(
                eq(PrintingRabbitConfig.EXCHANGE_PRINT),
                eq(PrintingRabbitConfig.ROUTING_KEY_TASK_PREFIX + 3L),
                any(SysPrintTask.class));
    }

    @Test
    @DisplayName("RabbitMQ 未启动 - 返回 false 且不抛异常")
    void testSendAmqpConnectException() {
        // 复现线上现场：Connection refused
        AmqpConnectException ex = new AmqpConnectException(new ConnectException("Connection refused"));
        doThrow(ex).when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class));

        boolean result = assertDoesNotThrow(() -> producer.sendTaskToClient(buildTask(), 3L));

        assertFalse(result, "MQ 连接失败必须返回 false，调用方据此落 FAILED");
    }

    @Test
    @DisplayName("其他运行时异常 - 返回 false 且不抛异常")
    void testSendOtherException() {
        doThrow(new IllegalStateException("序列化失败"))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class));

        boolean result = assertDoesNotThrow(() -> producer.sendTaskToClient(buildTask(), 3L));

        assertFalse(result);
    }

    @Test
    @DisplayName("状态广播异常被吞掉 - 不影响调用方")
    void testSendStatusUpdateSwallowException() {
        doThrow(new AmqpConnectException(new ConnectException("Connection refused")))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class));

        assertDoesNotThrow(() -> producer.sendStatusUpdate(1L, "PRINTING", "3"));
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(rabbitTemplate, atMost(1)).convertAndSend(anyString(), anyString(), captor.capture());
    }
}
