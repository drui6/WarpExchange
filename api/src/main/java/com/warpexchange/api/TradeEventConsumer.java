package com.warpexchange.api;

// JSON 反序列化：把成交事件消息体还原成 TradeEvent
import com.fasterxml.jackson.databind.ObjectMapper;
// 成交事件格式：引擎发布到 trade-events 主题
import com.warpexchange.common.event.TradeEvent;
// 行情服务：接收成交 Tick 聚合 K 线
import com.warpexchange.quotation.QuotationService;
// Spring Kafka 监听注解与组件注解
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 成交事件消费者：把引擎发布的成交喂给行情并广播。
 *
 * <p>启动时从头重放全部成交重建 K 线，
 * 之后实时接收新成交。行情是派生状态，
 * 丢了靠重放恢复，不单独落库。
 */
@Component
public class TradeEventConsumer {

    /** 行情服务：按成交价、数量、时间聚合四种周期 K 线。 */
    private final QuotationService quotationService;
    /** 行情推送处理器：成交更新行情后立刻广播最新快照。 */
    private final MarketWebSocketHandler marketHandler;
    /** JSON 反序列化工具：把消息体转成 TradeEvent。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 创建成交事件消费者。
     *
     * @param quotationService 行情服务
     * @param marketHandler    行情推送处理器
     */
    public TradeEventConsumer(QuotationService quotationService,
                              MarketWebSocketHandler marketHandler) {
        this.quotationService = quotationService;
        this.marketHandler = marketHandler;
    }

    /**
     * 消费一笔成交事件：更新行情并广播快照。
     *
     * @param json 成交事件 JSON 消息体
     * @throws Exception JSON 解析失败时抛出
     */
    @KafkaListener(topics = "trade-events")
    public void onTrade(String json) throws Exception {
        TradeEvent trade = objectMapper.readValue(json, TradeEvent.class);
        // onTick 只接收 Tick 对象，时间取事件时间保证重放一致
        quotationService.onTick(new QuotationService.Tick(
                trade.price(), trade.quantity(), trade.createdAt()));
        marketHandler.broadcast();
    }
}
