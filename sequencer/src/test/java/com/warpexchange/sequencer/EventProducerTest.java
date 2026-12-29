package com.warpexchange.sequencer;

// JSON 解析工具：把消息体反序列化回 SequencedEvent 核对字段
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向与定序事件格式
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Mockito：捕获发送参数、构造 KafkaTemplate 替身
import org.mockito.ArgumentCaptor;
// Spring Kafka 模板：被测 EventProducer 依赖
import org.springframework.kafka.core.KafkaTemplate;

// 金额类型与模拟 Kafka 回执的并发类型
import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

// 断言：相等 / 异常类型 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito 参数匹配与替身行为定义
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 事件生产者测试：用 KafkaTemplate 替身验证主题、key、JSON 内容与失败语义，
 * 不依赖本机 Kafka。
 */
class EventProducerTest {

    /** JSON 解析器，用来把消息体反序列化回 SequencedEvent 核对字段。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 发送成功：主题正确、key 为 sequenceId，JSON 可无损还原事件。 */
    @Test
    void sendShouldPublishJsonWithSequenceIdKey() throws Exception {
        KafkaTemplate<String, String> template = mockTemplate(
                CompletableFuture.completedFuture(null));
        EventProducer producer = new EventProducer(template);
        SequencedEvent event = SequencedEvent.createOrder(7, 6, 1234L, 2,
                Direction.BUY, new BigDecimal("60000"), new BigDecimal("0.5"));

        producer.send(event);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(template).send(eq(EventProducer.TOPIC), key.capture(), json.capture());
        assertEquals("7", key.getValue());
        assertEquals(event, MAPPER.readValue(json.getValue(), SequencedEvent.class));
    }

    /** Kafka 确认失败（如 acks=all 未拿到确认）时同步抛异常，不吞掉错误。 */
    @Test
    void sendShouldFailWhenBrokerRejects() {
        CompletableFuture<Object> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("broker down"));
        KafkaTemplate<String, String> template = mockTemplate(failed);
        EventProducer producer = new EventProducer(template);
        SequencedEvent event = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100"));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> producer.send(event));
        assertTrue(e.getMessage().contains("1"));
        assertInstanceOf(ExecutionException.class, e.getCause());
    }

    /** 5 秒未确认时超时抛异常，避免接口无限等待。 */
    @Test
    void sendShouldFailOnTimeout() {
        KafkaTemplate<String, String> template = mockTemplate(new CompletableFuture<>());
        EventProducer producer = new EventProducer(template);
        SequencedEvent event = SequencedEvent.cancelOrder(3, 2, 1000L, 2, 1);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> producer.send(event));
        assertInstanceOf(TimeoutException.class, e.getCause());
    }

    /** 发送被中断时恢复线程中断标志，不吞掉中断信号。 */
    @Test
    void sendShouldRestoreInterruptFlagOnInterruption() {
        KafkaTemplate<String, String> template = mockTemplate(new CompletableFuture<>());
        EventProducer producer = new EventProducer(template);
        SequencedEvent event = SequencedEvent.cancelOrder(4, 3, 1000L, 2, 1);
        Thread.currentThread().interrupt();
        try {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> producer.send(event));
            assertInstanceOf(InterruptedException.class, e.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            // 清理中断标志，避免污染同一线程上的后续测试
            Thread.interrupted();
        }
    }

    /** 构造一个返回指定 future 的 KafkaTemplate 替身。 */
    @SuppressWarnings("unchecked")
    private static KafkaTemplate<String, String> mockTemplate(CompletableFuture<?> future) {
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(anyString(), anyString(), anyString()))
                .thenReturn((CompletableFuture) future);
        return template;
    }
}
