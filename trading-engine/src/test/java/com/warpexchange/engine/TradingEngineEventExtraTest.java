package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向、订单状态
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderStatus;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// 引擎事件处理的返回类型
import com.warpexchange.engine.TradingEngine.ProcessResult;
import com.warpexchange.engine.TradingEngine.ProcessStatus;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为假 / 非空 / 为空 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件处理入口补充测试：按类型分发、过期事件、撤单事件、失败事件序号推进、双引擎重放。
 */
class TradingEngineEventExtraTest {

    /** 买家用户 ID。 */
    private static final long BUYER = 2L;
    /** 卖家用户 ID。 */
    private static final long SELLER = 3L;

    /**
     * 把字符串转成 BigDecimal，省得每处都写 new BigDecimal。
     *
     * @param value 数值字符串
     * @return 对应的 BigDecimal
     */
    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    /**
     * 断言用户某资产的可用余额。
     *
     * @param engine   交易引擎
     * @param userId   用户 ID
     * @param type     资产类型
     * @param expected 期望余额字符串
     */
    private static void assertAvailable(TradingEngine engine, long userId,
                                        AssetType type, String expected) {
        BigDecimal actual = engine.getAssets(userId).get(type).getAvailable();
        // 用 compareTo 比较，避免精度差异
        assertEquals(0, bd(expected).compareTo(actual),
                "user " + userId + " " + type + " expected " + expected + " but was " + actual);
    }

    /** 充值事件：入账并推进已处理序号，orderResult 为 null、matches 为空。 */
    @Test
    void depositEventShouldCreditBalanceAndAdvanceSequence() {
        TradingEngine engine = new TradingEngine();
        // 准备 1 号充值事件：给买家充 61000 美元
        SequencedEvent event = SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000"));

        // 处理充值事件
        ProcessResult result = engine.processEvent(event);

        // 状态为 PROCESSED 且序号推进到 1
        assertEquals(ProcessStatus.PROCESSED, result.status());
        assertNull(result.orderResult());
        assertTrue(result.matches().isEmpty());
        assertEquals(1, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "61000");
        assertTrue(engine.checkTotalZero());
    }

    /** 下单事件：挂单、撮合、清算都通过事件入口完成，返回下单结果和成交列表。 */
    @Test
    void createOrderEventsShouldMatchAndSettleThroughEventEntry() {
        TradingEngine engine = new TradingEngine();
        // 事件 1：卖家充 1 个 BTC
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                SELLER, AssetType.BTC, bd("1")));
        // 事件 2：买家充 61000 美元
        engine.processEvent(SequencedEvent.deposit(2, 1, 1100L,
                BUYER, AssetType.USD, bd("61000")));
        // 卖家挂单 60000 卖 1 BTC
        ProcessResult sellResult = engine.processEvent(SequencedEvent.createOrder(3, 2, 1200L,
                SELLER, Direction.SELL, bd("60000"), bd("1")));
        // 卖单挂簿成功，无成交
        assertEquals(ProcessStatus.PROCESSED, sellResult.status());
        assertNotNull(sellResult.orderResult());
        assertTrue(sellResult.orderResult().success());
        assertTrue(sellResult.matches().isEmpty());

        // 买家 61000 吃单，按 60000 成交并退差价
        ProcessResult buyResult = engine.processEvent(SequencedEvent.createOrder(4, 3, 1300L,
                BUYER, Direction.BUY, bd("61000"), bd("1")));
        // 买单吃单成功，产生一笔成交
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

    /** 迟到的旧事件序号小于等于已处理最大值，按 DUPLICATE 丢弃。 */
    @Test
    void olderEventShouldBeTreatedAsDuplicate() {
        TradingEngine engine = new TradingEngine();
        // 事件 1：买家充 1000 美元
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("1000")));
        // 事件 2：买家再充 1000 美元
        engine.processEvent(SequencedEvent.deposit(2, 1, 1100L,
                BUYER, AssetType.USD, bd("1000")));

        // 迟到的 1 号事件小于已处理最大值，按重复丢弃
        ProcessResult stale = engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("1000")));

        // 迟到事件返回 DUPLICATE，余额只入账两次
        assertEquals(ProcessStatus.DUPLICATE, stale.status());
        assertAvailable(engine, BUYER, AssetType.USD, "2000");
        assertEquals(2, engine.getLastProcessedSequenceId());
    }

    /** 撤单事件：解冻剩余资产，订单移出活动名单和盘口。 */
    @Test
    void cancelOrderEventShouldUnfreezeRemainingAssets() {
        TradingEngine engine = new TradingEngine();
        // 事件 1：买家充 61000 美元
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000")));
        // 事件 2：买家挂 1 BTC @ 60000
        engine.processEvent(SequencedEvent.createOrder(2, 1, 1100L,
                BUYER, Direction.BUY, bd("60000"), bd("1")));
        // 冻结 60000 后可用剩 1000
        assertAvailable(engine, BUYER, AssetType.USD, "1000");

        // 事件 3：买家撤销自己的买单
        ProcessResult cancel = engine.processEvent(SequencedEvent.cancelOrder(3, 2, 1200L,
                BUYER, 2));

        // 撤单事件处理成功，资产解冻
        assertEquals(ProcessStatus.PROCESSED, cancel.status());
        assertNull(cancel.orderResult());
        assertTrue(cancel.matches().isEmpty());
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "61000");
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 越权撤单：撤单被拒但事件算处理完成，序号照常推进，订单保留。 */
    @Test
    void cancelByWrongUserShouldBeIgnoredButStillAdvanceSequence() {
        TradingEngine engine = new TradingEngine();
        // 事件 1：买家充 61000 美元
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("61000")));
        // 事件 2：买家挂 1 BTC @ 60000
        engine.processEvent(SequencedEvent.createOrder(2, 1, 1100L,
                BUYER, Direction.BUY, bd("60000"), bd("1")));

        // 卖家发撤单事件撤买家的单：撤单被拒，但事件本身已处理，序号照常推进
        ProcessResult result = engine.processEvent(SequencedEvent.cancelOrder(3, 2, 1200L,
                SELLER, 2));

        // 越权撤单被拒但事件仍算已处理
        assertEquals(ProcessStatus.PROCESSED, result.status());
        assertEquals(3, engine.getLastProcessedSequenceId());
        assertEquals(1, engine.getOrders(BUYER).size());
        assertAvailable(engine, BUYER, AssetType.USD, "1000");
        assertTrue(engine.checkTotalZero());
    }

    /** 余额不足下单失败仍算 PROCESSED 并推进序号，后续事件不会被堵住。 */
    @Test
    void failedCreateOrderEventShouldStillAdvanceSequence() {
        TradingEngine engine = new TradingEngine();
        // 事件 1：买家只充 100 美元
        engine.processEvent(SequencedEvent.deposit(1, 0, 1000L,
                BUYER, AssetType.USD, bd("100")));

        // 余额不足，下单失败，但事件已处理，序号推进，后续事件不会卡死
        ProcessResult failed = engine.processEvent(SequencedEvent.createOrder(2, 1, 1100L,
                BUYER, Direction.BUY, bd("60000"), bd("1")));

        // 下单失败仍返回 PROCESSED
        assertEquals(ProcessStatus.PROCESSED, failed.status());
        assertFalse(failed.orderResult().success());
        assertTrue(failed.matches().isEmpty());
        assertEquals(2, engine.getLastProcessedSequenceId());
        assertAvailable(engine, BUYER, AssetType.USD, "100");

        // 事件 3：买家再充 200 美元
        ProcessResult next = engine.processEvent(SequencedEvent.deposit(3, 2, 1200L,
                BUYER, AssetType.USD, bd("200")));
        // 后续事件照常处理，余额累加
        assertEquals(ProcessStatus.PROCESSED, next.status());
        assertAvailable(engine, BUYER, AssetType.USD, "300");
        assertTrue(engine.checkTotalZero());
    }

    /** 两个引擎重放同一事件流，最终序号、账本、盘口完全一致。 */
    @Test
    void replayingSameEventStreamOnTwoEnginesShouldEndInSameState() {
        TradingEngine first = new TradingEngine();
        // 第二个引擎从空状态开始
        TradingEngine second = new TradingEngine();
        // 准备同一份事件流：充值、挂单、吃单
        SequencedEvent[] stream = {
                SequencedEvent.deposit(1, 0, 1000L, SELLER, AssetType.BTC, bd("1")),
                SequencedEvent.deposit(2, 1, 1100L, BUYER, AssetType.USD, bd("61000")),
                SequencedEvent.createOrder(3, 2, 1200L, SELLER, Direction.SELL,
                        bd("60000"), bd("1")),
                SequencedEvent.createOrder(4, 3, 1300L, BUYER, Direction.BUY,
                        bd("61000"), bd("1"))
        };

        // 两个引擎依次重放同一事件流
        for (TradingEngine engine : new TradingEngine[]{first, second}) {
            for (SequencedEvent event : stream) {
                assertEquals(ProcessStatus.PROCESSED, engine.processEvent(event).status());
            }
        }

        // 两边最终序号都为 4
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
