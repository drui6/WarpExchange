package com.warpexchange.api;

// 行情服务与 K 线周期
import com.warpexchange.quotation.KLineInterval;
import com.warpexchange.quotation.QuotationService;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;
// Mockito：验证成交后广播一次快照
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 成交事件消费者测试：验证 JSON 解析、行情聚合与广播。
 */
class TradeEventConsumerTest {

    /** 消费一条成交事件后更新最新价、K 线并广播一次快照。 */
    @Test
    void onTradeShouldUpdateQuotationAndBroadcast() throws Exception {
        QuotationService quotationService = new QuotationService();
        MarketWebSocketHandler marketHandler = mock(MarketWebSocketHandler.class);
        TradeEventConsumer consumer = new TradeEventConsumer(quotationService, marketHandler);

        consumer.onTrade("""
                {"sequenceId":13,"takerOrderId":13,"makerOrderId":12,
                 "price":"60000","quantity":"1","createdAt":1798437992406}
                """);

        assertEquals(0, new BigDecimal("60000").compareTo(quotationService.getLastPrice()));
        var kLines = quotationService.getKLines(KLineInterval.MINUTE, 10);
        assertEquals(1, kLines.size());
        assertEquals(0, new BigDecimal("1").compareTo(kLines.get(0).getVolume()));
        assertEquals(1, kLines.get(0).getTradeCount());
        verify(marketHandler, times(1)).broadcast();
    }
}
