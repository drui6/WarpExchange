package com.warpexchange.sequencer;

// JSON 序列化：把定序事件转成消息体
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// Spring Kafka 模板与组件注解
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

// 同步等待 Kafka 确认所需的并发类型
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 事件生产者：把定序事件发到 Kafka 主题 sequenced-events。
 *
 * <p>消息 key 用 sequenceId，主题单分区保证全局有序。
 * 发送同步等待确认：Kafka 没确认就抛异常，
 * 宁可接口报错，也不能事件落了库却没上 Kafka，
 * 下游引擎会缺号卡在 GAP。
 *
 * <p>事件用 JSON 传输，字段和数据库表一一对应，
 * 消费方反序列化回 SequencedEvent 即可。
 */
@Component
public class EventProducer {

    /** 事件主题名：单分区，保证事件全局有序。 */
    public static final String TOPIC = "sequenced-events";

    /** Kafka 模板：负责把消息发到指定主题。 */
    private final KafkaTemplate<String, String> kafkaTemplate;
    /** JSON 序列化工具：把 SequencedEvent 转成消息体。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建事件生产者。
     *
     * @param kafkaTemplate Spring Kafka 模板
     */
    public EventProducer(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * 同步发送事件，5 秒未确认抛 IllegalStateException。
     *
     * @param event 定序事件
     * @throws IllegalStateException 序列化失败、发送失败或超时
     */
    public void send(SequencedEvent event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            // key 用 sequenceId，配合单分区主题保证下游按全局顺序消费
            // 同步等 Kafka 确认（acks=all），没确认就抛异常，绝不让事件只落库不上 Kafka
            kafkaTemplate.send(TOPIC, String.valueOf(event.sequenceId()), json)
                    .get(5, TimeUnit.SECONDS);
        } catch (JsonProcessingException | InterruptedException
                 | ExecutionException | TimeoutException e) {
            if (e instanceof InterruptedException) {
                // 恢复中断标志，不吞掉线程中断信号
                Thread.currentThread().interrupt();
            }
            // 包装成运行时异常向上抛出，让接口返回失败
            throw new IllegalStateException("failed to publish event " + event.sequenceId(), e);
        }
    }
}
