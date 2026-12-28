package com.warpexchange.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.warpexchange.common.event.SequencedEvent;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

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
            kafkaTemplate.send(TOPIC, String.valueOf(event.sequenceId()), json)
                    .get(5, TimeUnit.SECONDS);
        } catch (JsonProcessingException | InterruptedException
                 | ExecutionException | TimeoutException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("failed to publish event " + event.sequenceId(), e);
        }
    }
}
