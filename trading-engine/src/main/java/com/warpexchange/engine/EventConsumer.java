package com.warpexchange.engine;

// JSON 反序列化：把消息体还原成 SequencedEvent
import com.fasterxml.jackson.databind.ObjectMapper;
// 定序事件与成交事件格式
import com.warpexchange.common.event.SequencedEvent;
import com.warpexchange.common.event.TradeEvent;
// Spring Kafka 监听注解与手动确认接口
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;

/**
 * 事件消费者：从 Kafka 接收定序事件喂给引擎。
 *
 * <p>手动 ack：处理成功且成交事件发布确认后才确认偏移量。
 * 重复事件引擎自动丢弃，照常 ack；
 * GAP 说明缺号，不 ack 并抛异常，等补齐或人工介入，
 * 绝不跳号处理，跳号就是账本错位。
 */
@Component
public class EventConsumer {

    /** 引擎状态：持有重放后的 TradingEngine 实例。 */
    private final EngineState engineState;
    /** 成交事件生产者：ack 前把本次撮合结果发布到 trade-events。 */
    private final TradeEventProducer tradeEventProducer;
    /** JSON 反序列化工具：把消息体还原成定序事件。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建事件消费者。
     *
     * @param engineState        引擎状态
     * @param tradeEventProducer 成交事件生产者
     */
    public EventConsumer(EngineState engineState, TradeEventProducer tradeEventProducer) {
        this.engineState = engineState;
        this.tradeEventProducer = tradeEventProducer;
    }

    /**
     * 消费一条定序事件，处理成功才手动提交偏移量。
     *
     * @param json 事件 JSON 消息体
     * @param ack  手动确认句柄
     * @throws Exception JSON 解析失败或事件缺号时抛出，缺号不 ack
     */
    @KafkaListener(topics = "sequenced-events")
    public void onEvent(String json, Acknowledgment ack) throws Exception {
        SequencedEvent event = objectMapper.readValue(json, SequencedEvent.class);
        TradingEngine.ProcessResult result = engineState.engine().processEvent(event);
        if (result.status() == TradingEngine.ProcessStatus.GAP) {
            throw new IllegalStateException("event gap at sequence " + event.sequenceId()
                    + ", last processed " + engineState.engine().getLastProcessedSequenceId());
        }
        // 先把本次撮合产生的成交发布出去，确认成功后再 ack 原事件
        result.matches().forEach(match -> tradeEventProducer.send(new TradeEvent(
                event.sequenceId(),
                match.takerOrder().getOrderId(),
                match.makerOrder().getOrderId(),
                match.price(), match.quantity(), event.createdAt())));
        // 重复事件（DUPLICATE）也确认偏移量，不阻塞后续事件
        ack.acknowledge();
        System.out.println("已处理事件 seq=" + event.sequenceId()
                + " type=" + event.type()
                + " status=" + result.status()
                + " matches=" + result.matches().size());
    }
}
