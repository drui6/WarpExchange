package com.warpexchange.quotation;

// 行情服务
import com.warpexchange.quotation.QuotationService;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;
// Mockito：模拟快照发布器并验证调用次数
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 成交消费者测试：把 Kafka 成交 JSON 喂给行情并触发快照发布。
 */
class TradeConsumerTest {

    /** 消费一条成交事件后更新最新价并发布一次快照。 */
    @Test
    void onTradeShouldFeedQuotationAndPublishSnapshot() throws Exception {
        QuotationService quotationService = new QuotationService();
        SnapshotPublisher snapshotPublisher = mock(SnapshotPublisher.class);
        TradeConsumer consumer = new TradeConsumer(quotationService, snapshotPublisher);

        consumer.onTrade("""
                {"sequenceId":13,"takerOrderId":13,"makerOrderId":12,
                 "price":"60000","quantity":"1","createdAt":1798437992406}
                """);

        assertEquals(0, new BigDecimal("60000").compareTo(quotationService.getLastPrice()));
        assertEquals(1, quotationService.getKLines(KLineInterval.MINUTE, 10).size());
        verify(snapshotPublisher, times(1)).publish();
    }
}
