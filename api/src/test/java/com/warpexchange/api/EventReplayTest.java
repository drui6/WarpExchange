package com.warpexchange.api;

// 公共模型：资产类型、买卖方向、资产实体
import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// 引擎处理结果
import com.warpexchange.engine.MatchResult;
import com.warpexchange.engine.TradingEngine;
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
// 资产 Map
import java.util.Map;

// 断言：相等 / 为空 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件重放恢复测试：模拟进程重启，用落库事件重建资产、盘口和 K 线，并验证定序器续号。
 */
class EventReplayTest {

    /**
     * 保存事件并交给引擎处理，成交同步喂行情，模拟一次正常的写请求。
     *
     * @param store           事件存储
     * @param engine          交易引擎
     * @param quotationService 行情服务
     * @param event           要处理的定序事件
     * @return 引擎处理结果
     */
    private static TradingEngine.ProcessResult apply(EventStore store, TradingEngine engine,
                                                     QuotationService quotationService,
                                                     SequencedEvent event) {
        store.save(event);
        TradingEngine.ProcessResult result = engine.processEvent(event);
        for (MatchResult match : result.matches()) {
            quotationService.onTick(new QuotationService.Tick(
                    match.price(), match.quantity(), event.createdAt()));
        }
        return result;
    }

    /** 重启后重放：资产、盘口、K 线全部恢复，定序器从最大序号继续发号。 */
    @Test
    void replayShouldRestoreAssetsOrderBookKLinesAndContinueSequence() {
        JdbcTemplate jdbcTemplate = TestDatabase.newJdbcTemplate();
        EventStore store = new EventStore(jdbcTemplate);
        Sequencer sequencer = new Sequencer(store.maxSequenceId());
        TradingEngine engine = new TradingEngine();
        QuotationService quotationService = new QuotationService();

        // 卖家 2 充 1 BTC，买家 3 充 61000 USD；卖家挂 60000 卖 1 BTC，买家出 61000 买 1 BTC 成交
        apply(store, engine, quotationService,
                sequencer.sequenceDeposit(2, AssetType.BTC, new BigDecimal("1")));
        apply(store, engine, quotationService,
                sequencer.sequenceDeposit(3, AssetType.USD, new BigDecimal("61000")));
        apply(store, engine, quotationService,
                sequencer.sequenceCreateOrder(2, Direction.SELL,
                        new BigDecimal("60000"), new BigDecimal("1")));
        apply(store, engine, quotationService,
                sequencer.sequenceCreateOrder(3, Direction.BUY,
                        new BigDecimal("61000"), new BigDecimal("1")));
        assertEquals(4, engine.getLastProcessedSequenceId());

        // 模拟进程重启：内存状态全部丢弃，只保留数据库里的 JdbcTemplate
        EventStore restartedStore = new EventStore(jdbcTemplate);
        Sequencer restartedSequencer = new Sequencer(restartedStore.maxSequenceId());
        QuotationService restartedQuotation = new QuotationService();
        TradingEngine restartedEngine =
                new ApiApplication().tradingEngine(restartedStore, restartedQuotation);

        // 引擎进度和定序器续号点都恢复到最大序号
        assertEquals(4, restartedEngine.getLastProcessedSequenceId());
        assertEquals(4, restartedSequencer.getLastSequenceId());

        // 资产恢复：卖家得 60000 USD，买家剩 1000 USD 和 1 BTC
        Map<AssetType, AssetEntity> sellerAssets = restartedEngine.getAssets(2);
        assertEquals(0, new BigDecimal("60000").compareTo(
                sellerAssets.get(AssetType.USD).getAvailable()));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                sellerAssets.get(AssetType.BTC).getAvailable()));
        Map<AssetType, AssetEntity> buyerAssets = restartedEngine.getAssets(3);
        assertEquals(0, new BigDecimal("1000").compareTo(
                buyerAssets.get(AssetType.USD).getAvailable()));
        assertEquals(0, new BigDecimal("1").compareTo(
                buyerAssets.get(AssetType.BTC).getAvailable()));
        assertTrue(restartedEngine.checkTotalZero());

        // 盘口恢复：一单全成交，买卖盘都为空
        assertTrue(restartedEngine.getBuyBook().isEmpty());
        assertTrue(restartedEngine.getSellBook().isEmpty());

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
        apply(restartedStore, restartedEngine, restartedQuotation, next);
        assertEquals(5, restartedEngine.getLastProcessedSequenceId());
        assertEquals(0, new BigDecimal("60005").compareTo(
                restartedEngine.getAssets(2).get(AssetType.USD).getAvailable()));
    }
}
