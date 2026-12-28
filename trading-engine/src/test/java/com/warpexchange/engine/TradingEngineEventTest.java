package com.warpexchange.engine;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.event.SequencedEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引擎事件流测试：去重、查漏、多 Maker 成交回归。
 */
class TradingEngineEventTest {

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static void assertAvailable(TradingEngine engine, long userId,
                                        AssetType type, String expected) {
        BigDecimal actual = engine.getAssets(userId).get(type).getAvailable();
        assertEquals(0, bd(expected).compareTo(actual),
                "user " + userId + " " + type + " expected " + expected + " but was " + actual);
    }

    @Test
    void duplicateEventIgnored() {
        TradingEngine engine = new TradingEngine();
        SequencedEvent deposit = SequencedEvent.deposit(
                1, 0, 1000, 2, AssetType.USD, bd("10000"));

        assertEquals(TradingEngine.ProcessStatus.PROCESSED,
                engine.processEvent(deposit).status());
        // 同一事件重复投递：丢弃，不重复给钱
        assertEquals(TradingEngine.ProcessStatus.DUPLICATE,
                engine.processEvent(deposit).status());
        assertAvailable(engine, 2, AssetType.USD, "10000");
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void gapPausesUntilFilled() {
        TradingEngine engine = new TradingEngine();
        SequencedEvent first = SequencedEvent.deposit(
                1, 0, 1000, 2, AssetType.USD, bd("10000"));
        SequencedEvent second = SequencedEvent.deposit(
                2, 1, 2000, 2, AssetType.USD, bd("5000"));
        SequencedEvent third = SequencedEvent.deposit(
                3, 2, 3000, 2, AssetType.USD, bd("1000"));

        engine.processEvent(first);
        // 第二个事件丢了，第三个先到：GAP，不处理，序号不推进
        assertEquals(TradingEngine.ProcessStatus.GAP,
                engine.processEvent(third).status());
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertAvailable(engine, 2, AssetType.USD, "10000");

        // 补齐第二个，再处理第三个，链条恢复
        assertEquals(TradingEngine.ProcessStatus.PROCESSED,
                engine.processEvent(second).status());
        assertEquals(TradingEngine.ProcessStatus.PROCESSED,
                engine.processEvent(third).status());
        assertAvailable(engine, 2, AssetType.USD, "16000");
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void takerEatsMultipleMakers() {
        TradingEngine engine = new TradingEngine();
        // 事件 1、2：两个卖家各充 1 个 BTC；事件 3：买家充 130000 美元
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000, 3, AssetType.BTC, bd("1")));
        engine.processEvent(SequencedEvent.deposit(2, 1, 2000, 4, AssetType.BTC, bd("1")));
        engine.processEvent(SequencedEvent.deposit(3, 2, 3000, 2, AssetType.USD, bd("130000")));
        // 事件 4：卖家 3 挂 60000；事件 5：卖家 4 挂 61000
        engine.processEvent(SequencedEvent.createOrder(
                4, 3, 4000, 3, Direction.SELL, bd("60000"), bd("1")));
        engine.processEvent(SequencedEvent.createOrder(
                5, 4, 5000, 4, Direction.SELL, bd("61000"), bd("1")));

        // 事件 6：买家出价 62000 买 2 个，一笔吃掉两个 Maker
        // 回归点：修复前第二笔 settle 会抛 order not found
        var result = engine.processEvent(SequencedEvent.createOrder(
                6, 5, 6000, 2, Direction.BUY, bd("62000"), bd("2")));
        assertEquals(TradingEngine.ProcessStatus.PROCESSED, result.status());
        assertEquals(2, result.matches().size());
        // 价格优先：先吃 60000 的，再吃 61000 的
        assertEquals(0, bd("60000").compareTo(result.matches().get(0).price()));
        assertEquals(0, bd("61000").compareTo(result.matches().get(1).price()));

        // 验账：买家冻结 124000，实付 121000，退差额 3000，得 2 个 BTC
        assertAvailable(engine, 2, AssetType.USD, "9000");
        assertAvailable(engine, 2, AssetType.BTC, "2");
        assertAvailable(engine, 3, AssetType.USD, "60000");
        assertAvailable(engine, 4, AssetType.USD, "61000");
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.getOrders(2).isEmpty());
        assertTrue(engine.checkTotalZero());
    }
}
