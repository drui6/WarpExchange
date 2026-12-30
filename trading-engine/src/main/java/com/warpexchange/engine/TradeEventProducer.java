package com.warpexchange.engine;

// JSON 序列化：把成交事件转成消息体
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
// 成交事件格式
import com.warpexchange.common.event.TradeEvent;
// Spring Kafka 模板与组件注解
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

// 同步等待 Kafka 确认所需的并发类型
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 成交事件生产者：撮合成功后把每笔成交发到 trade-events。
 *
 * <p>同步等待 Kafka 确认才返回，消费方随后才 ack 原事件。
 * 已知取舍：发布成功但 ack 前崩溃，原事件会重投，
 * 引擎去重后不再产生 matches，成交事件不会重复发；
 * 反过来发布失败抛异常不 ack，原事件重投时引擎已处理过
 * 会判 DUPLICATE，成交事件可能丢失。彻底解决靠发件箱模式，
 * 先记账后补发，这笔账先记下。
 */
@Component
public class TradeEventProducer {

    /** 成交事件主题名：单分区，保证成交按全局顺序发布。 */
    public static final String TOPIC = "trade-events";

    /** Kafka 模板：负责把成交消息发到指定主题。 */
    private final KafkaTemplate<String, String> kafkaTemplate;
    /** JSON 序列化工具：把 TradeEvent 转成消息体。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建成交事件生产者。
     *
     * @param kafkaTemplate Spring Kafka 模板
     */
    public TradeEventProducer(KafkaTemplate<String, String> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    /**
     * 同步发送成交事件，5 秒未确认抛 IllegalStateException。
     *
     * @param trade 成交事件
     * @throws IllegalStateException 序列化失败、发送失败或超时
     */
    public void send(TradeEvent trade) {
        try {
            String json = objectMapper.writeValueAsString(trade);
            // key 用 sequenceId，配合单分区主题保证下游按全局顺序消费
            kafkaTemplate.send(TOPIC, String.valueOf(trade.sequenceId()), json)
                    .get(5, TimeUnit.SECONDS);
        } catch (JsonProcessingException | InterruptedException
                 | ExecutionException | TimeoutException e) {
            if (e instanceof InterruptedException) {
                // 恢复中断标志，不吞掉线程中断信号
                Thread.currentThread().interrupt();
            }
            // 包装成运行时异常抛出，不 ack 原事件等待重投
            throw new IllegalStateException("failed to publish trade " + trade, e);
        }
    }
}
