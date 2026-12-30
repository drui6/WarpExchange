package com.warpexchange.quotation;

// JSON 反序列化：把成交事件消息体还原成 TradeEvent
import com.fasterxml.jackson.databind.ObjectMapper;
// 成交事件格式：引擎发布到 trade-events 主题
import com.warpexchange.common.event.TradeEvent;
// Spring Kafka 监听注解与组件注解
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 成交消费者：成交喂给行情聚合，随后发布新快照。
 *
 * <p>启动时从头重放历史成交，K 线自动重建。
 */
@Component
public class TradeConsumer {

    /** 行情服务：聚合 K 线与最新价。 */
    private final QuotationService quotationService;
    /** 快照发布器：把最新行情写进 Redis。 */
    private final SnapshotPublisher snapshotPublisher;
    /** JSON 反序列化工具：把消息体转成 TradeEvent。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建成交消费者。
     *
     * @param quotationService  行情服务
     * @param snapshotPublisher 快照发布器
     */
    public TradeConsumer(QuotationService quotationService,
                         SnapshotPublisher snapshotPublisher) {
        this.quotationService = quotationService;
        // 注入快照发布器
        this.snapshotPublisher = snapshotPublisher;
    }

    /**
     * 消费一笔成交事件：更新行情并发布新快照。
     *
     * @param json 成交事件 JSON 消息体
     * @throws Exception JSON 解析失败时抛出
     */
    @KafkaListener(topics = "trade-events")
    public void onTrade(String json) throws Exception {
        // 把消息体反序列化成成交事件
        TradeEvent trade = objectMapper.readValue(json, TradeEvent.class);
        // onTick 只接收 Tick 对象，时间取事件时间保证重放一致
        quotationService.onTick(new QuotationService.Tick(
                trade.price(), trade.quantity(), trade.createdAt()));
        // 聚合完立即刷新并推送新快照
        snapshotPublisher.publish();
    }
}
