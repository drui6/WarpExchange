package com.warpexchange.engine;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderStatus;
import com.warpexchange.common.event.SequencedEvent;
import com.warpexchange.engine.TradingEngine.ProcessResult;
import com.warpexchange.engine.TradingEngine.ProcessStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件处理入口测试：去重、查漏、按类型分发以及序号推进。
 */
class TradingEngineEventTest {

    private static final long BUYER = 2L;
    private static final long SELLER = 3L;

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
    void depositEventShouldCreditBalanceAndAdvanceSequence() {
        TradingEngine engine = new TradingEngine();
        SequencedEvent event = SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000"));

        ProcessResult result = engine.processEvent(event);

        assertEquals(ProcessStatus.PROCESSED, result.status());
        assertNull(result.orderResult());
        assertTrue(result.matches().isEmpty());
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "61000");
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void createOrderEventsShouldMatchAndSettleThroughEventEntry() {
        TradingEngine engine = new TradingEngine();
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                SELLER, AssetType.BTC, bd("1")));
        engine.processEvent(SequencedEvent.deposit(2, 1, 1100L,
                BUYER, AssetType.USD, bd("61000")));
        // 卖家挂单 60000 卖 1 BTC
        ProcessResult sellResult = engine.processEvent(SequencedEvent.createOrder(3, 2, 1200L,
                SELLER, Direction.SELL, bd("60000"), bd("1")));
        assertEquals(ProcessStatus.PROCESSED, sellResult.status());
        assertNotNull(sellResult.orderResult());
        assertTrue(sellResult.orderResult().success());
        assertTrue(sellResult.matches().isEmpty());

        // 买家 61000 吃单，按 60000 成交并退差价
        ProcessResult buyResult = engine.processEvent(SequencedEvent.createOrder(4, 3, 1300L,
                BUYER, Direction.BUY, bd("61000"), bd("1")));
        assertEquals(ProcessStatus.PROCESSED, buyResult.status());
        assertEquals(1, buyResult.matches().size());
        assertEquals(0, bd("60000").compareTo(buyResult.matches().get(0).price()));
        assertEquals(OrderStatus.FULLY_FILLED, buyResult.orderResult().order().getStatus());
        assertEquals(4, engine.getLastProcessedSequenceId());

        assertAvailable(engine, BUYER, AssetType.USD, "1000");
        assertAvailable(engine, BUYER, AssetType.BTC, "1");
        assertAvailable(engine, SELLER, AssetType.USD, "60000");
        assertAvailable(engine, SELLER, AssetType.BTC, "0");
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void duplicateEventShouldBeDroppedWithoutDoubleCrediting() {
        TradingEngine engine = new TradingEngine();
        SequencedEvent deposit = SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000"));

        assertEquals(ProcessStatus.PROCESSED, engine.processEvent(deposit).status());
        // 消息中间件重复投递同一条充值事件
        ProcessResult duplicate = engine.processEvent(deposit);

        assertEquals(ProcessStatus.DUPLICATE, duplicate.status());
        assertNull(duplicate.orderResult());
        assertTrue(duplicate.matches().isEmpty());
        // 钱只到账一次，序号不动
        assertAvailable(engine, BUYER, AssetType.USD, "61000");
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void olderEventShouldBeTreatedAsDuplicate() {
        TradingEngine engine = new TradingEngine();
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("1000")));
        engine.processEvent(SequencedEvent.deposit(2, 1, 1100L,
                BUYER, AssetType.USD, bd("1000")));

        // 迟到的 1 号事件小于已处理最大值，按重复丢弃
        ProcessResult stale = engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("1000")));

        assertEquals(ProcessStatus.DUPLICATE, stale.status());
        assertAvailable(engine, BUYER, AssetType.USD, "2000");
        assertEquals(2, engine.getLastProcessedSequenceId());
    }

    @Test
    void gapEventShouldPauseUntilMissingEventIsReplayed() {
        TradingEngine engine = new TradingEngine();
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("1000")));

        // 2 号事件丢了，先来了 3 号：previousId=2 对不上，返回 GAP 不处理
        SequencedEvent gap = SequencedEvent.deposit(3, 2, 1300L,
                BUYER, AssetType.USD, bd("3000"));
        ProcessResult gapResult = engine.processEvent(gap);
        assertEquals(ProcessStatus.GAP, gapResult.status());
        assertNull(gapResult.orderResult());
        assertTrue(gapResult.matches().isEmpty());
        assertAvailable(engine, BUYER, AssetType.USD, "1000");
        assertEquals(1, engine.getLastProcessedSequenceId());

        // 补回 2 号事件后，3 号重试成功
        assertEquals(ProcessStatus.PROCESSED, engine.processEvent(
                SequencedEvent.deposit(2, 1, 1200L,
                        BUYER, AssetType.USD, bd("2000"))).status());
        assertEquals(ProcessStatus.PROCESSED, engine.processEvent(gap).status());
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "6000");
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void cancelOrderEventShouldUnfreezeRemainingAssets() {
        TradingEngine engine = new TradingEngine();
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000")));
        engine.processEvent(SequencedEvent.createOrder(2, 1, 1100L,
                BUYER, Direction.BUY, bd("60000"), bd("1")));
        assertAvailable(engine, BUYER, AssetType.USD, "1000");

        ProcessResult cancel = engine.processEvent(SequencedEvent.cancelOrder(3, 2, 1200L,
                BUYER, 2));

        assertEquals(ProcessStatus.PROCESSED, cancel.status());
        assertNull(cancel.orderResult());
        assertTrue(cancel.matches().isEmpty());
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "61000");
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void cancelByWrongUserShouldBeIgnoredButStillAdvanceSequence() {
        TradingEngine engine = new TradingEngine();
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000")));
        engine.processEvent(SequencedEvent.createOrder(2, 1, 1100L,
                BUYER, Direction.BUY, bd("60000"), bd("1")));

        // 卖家发撤单事件撤买家的单：撤单被拒，但事件本身已处理，序号照常推进
        ProcessResult result = engine.processEvent(SequencedEvent.cancelOrder(3,2, 1200L,
                SELLER, 2));

        assertEquals(ProcessStatus.PROCESSED, result.status());
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertEquals(1, engine.getOrders(BUYER).size());
        assertAvailable(engine, BUYER, AssetType.USD, "1000");
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void failedCreateOrderEventShouldStillAdvanceSequence() {
        TradingEngine engine = new TradingEngine();
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("100")));

        // 余额不足，下单失败，但事件已处理，序号推进，后续事件不会卡死
        ProcessResult failed = engine.processEvent(SequencedEvent.createOrder(2, 1, 1100L,
                BUYER, Direction.BUY, bd("60000"), bd("1")));

        assertEquals(ProcessStatus.PROCESSED, failed.status());
        assertFalse(failed.orderResult().success());
        assertTrue(failed.matches().isEmpty());
        assertEquals(2, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "100");

        ProcessResult next = engine.processEvent(SequencedEvent.deposit(3, 2, 1200L,
                BUYER, AssetType.USD, bd("200")));
        assertEquals(ProcessStatus.PROCESSED, next.status());
        assertAvailable(engine, BUYER, AssetType.USD, "300");
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void replayingSameEventStreamOnTwoEnginesShouldEndInSameState() {
        TradingEngine first = new TradingEngine();
        TradingEngine second = new TradingEngine();
        SequencedEvent[] stream = {
                SequencedEvent.deposit(1, 0, 1000L, SELLER, AssetType.BTC, bd("1")),
                SequencedEvent.deposit(2, 1, 1100L, BUYER, AssetType.USD, bd("61000")),
                SequencedEvent.createOrder(3, 2, 1200L, SELLER, Direction.SELL,
                        bd("60000"), bd("1")),
                SequencedEvent.createOrder(4, 3, 1300L, BUYER, Direction.BUY,
                        bd("61000"), bd("1"))
        };

        for (TradingEngine engine : new TradingEngine[]{first, second}) {
            for (SequencedEvent event : stream) {
                assertEquals(ProcessStatus.PROCESSED, engine.processEvent(event).status());
            }
        }

        assertEquals(4, first.getLastProcessedSequenceId());
        assertEquals(4, second.getLastProcessedSequenceId());
        assertAvailable(first, BUYER, AssetType.USD, "1000");
        assertAvailable(second, BUYER, AssetType.USD, "1000");
        assertAvailable(first, SELLER, AssetType.USD, "60000");
        assertAvailable(second, SELLER, AssetType.USD, "60000");
        assertTrue(first.getBuyBook().isEmpty());
        assertTrue(second.getBuyBook().isEmpty());
        assertTrue(first.getSellBook().isEmpty());
        assertTrue(second.getSellBook().isEmpty());
        assertTrue(first.checkTotalZero());
        assertTrue(second.checkTotalZero());
    }
}
