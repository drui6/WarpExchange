package com.warpexchange.api;

// JSON 序列化工具：模拟 Kafka trade-events 消息体
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件与成交事件格式
import com.warpexchange.common.event.SequencedEvent;
import com.warpexchange.common.event.TradeEvent;
// 行情服务与 K 线周期
import com.warpexchange.quotation.KLine;
import com.warpexchange.quotation.KLineInterval;
import com.warpexchange.quotation.QuotationService;
// 定序器
import com.warpexchange.sequencer.Sequencer;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// JdbcTemplate：测试用内存库
import org.springframework.jdbc.core.JdbcTemplate;

// 金额类型
import java.math.BigDecimal;
// 列表接口
import java.util.List;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;
// Mockito：行情推送处理器替身，只验证行情重建
import static org.mockito.Mockito.mock;

/**
 * 事件重放恢复测试：模拟 API 进程重启，用落库事件给定序器续号，
 * 并用 Kafka 成交事件重建 K 线（账本恢复由独立引擎负责）。
 */
class EventReplayTest {

    /** 共享 JSON 序列化器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 重启后事件表续号不断链，成交事件重放恢复最新价与 K 线。 */
    @Test
    void replayShouldRestoreSequenceAndKLinesFromEvents() throws Exception {
        JdbcTemplate jdbcTemplate = TestDatabase.newJdbcTemplate();
        EventStore store = new EventStore(jdbcTemplate);
        Sequencer sequencer = new Sequencer(store.maxSequenceId());

        // 模拟重启前落库的四笔事件（含一笔 60000 成交）
        SequencedEvent depositSeller = sequencer.sequenceDeposit(
                2, AssetType.BTC, new BigDecimal("1"));
        SequencedEvent depositBuyer = sequencer.sequenceDeposit(
                3, AssetType.USD, new BigDecimal("61000"));
        SequencedEvent sell = sequencer.sequenceCreateOrder(
                2, Direction.SELL, new BigDecimal("60000"), new BigDecimal("1"));
        SequencedEvent buy = sequencer.sequenceCreateOrder(
                3, Direction.BUY, new BigDecimal("61000"), new BigDecimal("1"));
        for (SequencedEvent event : List.of(depositSeller, depositBuyer, sell, buy)) {
            store.save(event);
        }

        // 模拟进程重启：内存状态全部丢弃，只保留数据库里的事件表与 Kafka 成交流
        EventStore restartedStore = new EventStore(jdbcTemplate);
        Sequencer restartedSequencer = new Sequencer(restartedStore.maxSequenceId());
        assertEquals(4, restartedStore.loadAll().size());
        assertEquals(4, restartedSequencer.getLastSequenceId());

        QuotationService restartedQuotation = new QuotationService();
        TradeEventConsumer consumer = new TradeEventConsumer(
                restartedQuotation, mock(MarketWebSocketHandler.class));
        TradeEvent trade = new TradeEvent(buy.sequenceId(), 4, 3,
                new BigDecimal("60000"), new BigDecimal("1"), buy.createdAt());
        consumer.onTrade(MAPPER.writeValueAsString(trade));

        // 行情恢复：最新价 60000，MINUTE 一根 K 线开高低收 60000、量 1、笔数 1
        assertEquals(0, new BigDecimal("60000").compareTo(restartedQuotation.getLastPrice()));
        var kLines = restartedQuotation.getKLines(KLineInterval.MINUTE, 10);
        assertEquals(1, kLines.size());
        KLine kLine = kLines.get(0);
        assertEquals(0, new BigDecimal("60000").compareTo(kLine.getClose()));
        assertEquals(0, new BigDecimal("1").compareTo(kLine.getVolume()));
        assertEquals(1, kLine.getTradeCount());

        // 重启后新事件从 5 号继续，链条不断
        SequencedEvent next = restartedSequencer.sequenceDeposit(
                2, AssetType.USD, new BigDecimal("5"));
        assertEquals(5, next.sequenceId());
        assertEquals(4, next.previousId());
        restartedStore.save(next);
        assertEquals(5, restartedStore.maxSequenceId());
    }
}
