package com.warpexchange.engine;

// JSON 反序列化：把消息体还原成 SequencedEvent
import com.fasterxml.jackson.databind.ObjectMapper;
// 定序事件、成交事件与已处理通知格式
import com.warpexchange.common.event.ProcessedEvent;
import com.warpexchange.common.event.SequencedEvent;
import com.warpexchange.common.event.TradeEvent;
// Spring Kafka 监听注解、手动确认接口与发送模板
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;

// 同步等待 Kafka 确认所需的并发类型
import java.util.concurrent.TimeUnit;

/**
 * 事件消费者：从 Kafka 接收定序事件喂给引擎。
 *
 * <p>手动 ack：处理成功且成交事件发布确认后才确认偏移量。
 * 重复事件引擎自动丢弃，照常 ack；
 * GAP 说明缺号，不 ack 并抛异常，等补齐或人工介入，
 * 绝不跳号处理，跳号就是账本错位。
 *
 * <p>每处理完一个事件都在 ack 前发一条已处理通知到 processed-events，
 * 下游（quotation）据此刷新行情快照，挂单、撤单不产生交也能及时更新盘口。
 */
@Component
public class EventConsumer {

    /** 已处理通知主题名：引擎每处理完一个定序事件发一条。 */
    public static final String PROCESSED_TOPIC = "processed-events";

    /** 引擎状态：持有重放后的 TradingEngine 实例。 */
    private final EngineState engineState;
    /** 成交事件生产者：ack 前把本次撮合结果发布到 trade-events。 */
    private final TradeEventProducer tradeEventProducer;
    /** Kafka 模板：ack 前把已处理通知发到 processed-events。 */
    private final KafkaTemplate<String, String> kafkaTemplate;
    /** JSON 反序列化工具：把消息体还原成定序事件。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建事件消费者。
     *
     * @param engineState        引擎状态
     * @param tradeEventProducer 成交事件生产者
     * @param kafkaTemplate      Kafka 模板，用于发送已处理通知
     */
    public EventConsumer(EngineState engineState, TradeEventProducer tradeEventProducer,
                         KafkaTemplate<String, String> kafkaTemplate) {
        this.engineState = engineState;
        // 注入成交事件生产者
        this.tradeEventProducer = tradeEventProducer;
        // 注入 Kafka 模板
        this.kafkaTemplate = kafkaTemplate;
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
        // 把事件交给引擎处理，返回处理结果
        TradingEngine.ProcessResult result = engineState.engine().processEvent(event);
        // 缺号（GAP）不 ack 直接抛异常，等补齐再继续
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
        // 成交事件发布之后、ack 之前发已处理通知，此时引擎状态与盘口已是最新
        kafkaTemplate.send(PROCESSED_TOPIC, String.valueOf(event.sequenceId()),
                        objectMapper.writeValueAsString(
                                new ProcessedEvent(event.sequenceId(), event.type())))
                .get(5, TimeUnit.SECONDS);
        // 重复事件（DUPLICATE）也确认偏移量，不阻塞后续事件
        ack.acknowledge();
        // 打印处理结果日志，便于排查
        System.out.println("已处理事件 seq=" + event.sequenceId()
                + " type=" + event.type()
                + " status=" + result.status()
                + " matches=" + result.matches().size());
    }
}
