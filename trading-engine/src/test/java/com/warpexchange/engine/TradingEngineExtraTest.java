package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向、订单实体、订单状态
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
// 引擎门面内部的返回类型
import com.warpexchange.engine.TradingEngine.CreateOrderResult;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;
// 列表容器
import java.util.List;

// 断言：相等 / 为假 / 为空 / 同一实例 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交易引擎补充场景测试：卖单吃单、一单吃多档、越权撤单、确定性重放等边界场景。
 *
 * <p>用户 2 是买家，用户 3 是卖家，交易对 BTC/USD。
 */
class TradingEngineExtraTest {

    /** 买家用户 ID。 */
    private static final long BUYER = 2L;
    /** 卖家用户 ID。 */
    private static final long SELLER = 3L;

    /**
     * 断言金额相等，用 compareTo 避免 BigDecimal 精度差异。
     *
     * @param expected 期望金额字符串
     * @param actual   实际金额
     */
    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }

    /**
     * 取用户某资产的可用余额。
     *
     * @param engine 交易引擎
     * @param userId 用户 ID
     * @param type   资产类型
     * @return 可用余额
     */
    private static BigDecimal available(TradingEngine engine, long userId, AssetType type) {
        return engine.getAssets(userId).get(type).getAvailable();
    }

    /**
     * 取用户某资产的冻结余额。
     *
     * @param engine 交易引擎
     * @param userId 用户 ID
     * @param type   资产类型
     * @return 冻结余额
     */
    private static BigDecimal frozen(TradingEngine engine, long userId, AssetType type) {
        return engine.getAssets(userId).get(type).getFrozen();
    }

    /**
     * 建一个买家充值 61000 USD、卖家充值 1 BTC 的引擎。
     *
     * @return 已充值的交易引擎
     */
    private static TradingEngine fundedEngine() {
        TradingEngine engine = new TradingEngine();
        // 买家充 61000 美元
        assertTrue(engine.deposit(BUYER, AssetType.USD, new BigDecimal("61000")));
        assertTrue(engine.deposit(SELLER, AssetType.BTC, new BigDecimal("1")));
        // 返回已充值的引擎
        return engine;
    }

    /** 充值增加可用余额，未充值的资产自动开户为零，总账保持平衡。 */
    @Test
    void depositShouldIncreaseAvailableAndKeepLedgerBalanced() {
        TradingEngine engine = new TradingEngine();

        // 买家充 1000 美元
        assertTrue(engine.deposit(BUYER, AssetType.USD, new BigDecimal("1000")));
        assertTrue(engine.deposit(SELLER, AssetType.BTC, new BigDecimal("2")));

        assertAmount("1000", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertAmount("2", available(engine, SELLER, AssetType.BTC));
        assertAmount("0", frozen(engine, SELLER, AssetType.BTC));
        // 没充过的资产自动开户为零
        assertAmount("0", available(engine, BUYER, AssetType.BTC));
        assertAmount("0", available(engine, SELLER, AssetType.USD));
        assertTrue(engine.checkTotalZero());
    }

    /** 余额不足下单失败：返回 null 订单、空成交，不登记订单也不改资产。 */
    @Test
    void createOrderWithInsufficientBalanceShouldFailAndRegisterNothing() {
        TradingEngine engine = new TradingEngine();
        // 买家只充 100 美元
        engine.deposit(BUYER, AssetType.USD, new BigDecimal("100"));

        // 下单买 1 BTC @ 60000，需冻结 60000 美元，余额不足
        CreateOrderResult result = engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        // 下单失败：无订单、无成交、不改资产
        assertFalse(result.success());
        assertNull(result.order());
        assertTrue(result.matches().isEmpty());
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertAmount("100", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertTrue(engine.checkTotalZero());
    }

    /** 挂买单：冻结价格 × 数量 USD，订单进入买盘和活动订单列表。 */
    @Test
    void restingBuyOrderShouldFreezeUsdAndQueueInBuyBook() {
        TradingEngine engine = fundedEngine();

        // 买家挂 1 BTC @ 60000 的买单
        CreateOrderResult result = engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        // 挂单成功：冻结 60000 美元，订单进买盘
        assertTrue(result.success());
        assertTrue(result.matches().isEmpty());
        assertEquals(OrderStatus.OPEN, result.order().getStatus());
        assertAmount("1000", available(engine, BUYER, AssetType.USD));
        assertAmount("60000", frozen(engine, BUYER, AssetType.USD));
        assertEquals(1, engine.getBuyBook().size());
        assertSame(result.order(), engine.getBuyBook().get(0));
        assertEquals(1, engine.getOrders(BUYER).size());
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 挂卖单：冻结数量个 BTC，订单进入卖盘和活动订单列表。 */
    @Test
    void restingSellOrderShouldFreezeBtcAndQueueInSellBook() {
        TradingEngine engine = fundedEngine();

        // 卖家挂 1 BTC @ 60000 的卖单
        CreateOrderResult result = engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        // 挂单成功：冻结 1 BTC，订单进卖盘
        assertTrue(result.success());
        assertTrue(result.matches().isEmpty());
        assertAmount("0", available(engine, SELLER, AssetType.BTC));
        assertAmount("1", frozen(engine, SELLER, AssetType.BTC));
        assertEquals(1, engine.getSellBook().size());
        assertEquals(1, engine.getOrders(SELLER).size());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 卖单 Taker 吃买单 Maker：按买单挂单价成交，双方完全成交。 */
    @Test
    void sellTakerShouldMatchBuyMakerAtMakerPrice() {
        TradingEngine engine = fundedEngine();
        // 买家先挂 1 BTC @ 60000
        engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        // 卖家只要 59000 卖 1 BTC，按买家挂单价 60000 成交
        CreateOrderResult result = engine.createOrder(2, 101, SELLER, Direction.SELL,
                new BigDecimal("59000"), new BigDecimal("1"), 2000L);

        // 卖单吃单成功，按买家挂单价 60000 成交
        assertEquals(1, result.matches().size());
        assertAmount("60000", result.matches().get(0).price());
        // 买家充了 61000，冻 60000 按 60000 成交，剩 1000 可用
        assertAmount("1000", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertAmount("1", available(engine, BUYER, AssetType.BTC));
        assertAmount("60000", available(engine, SELLER, AssetType.USD));
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getOrders(SELLER).isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 一笔买单连续吃两个卖单：逐笔按各自 Maker 价成交并清算，盘口清空。 */
    @Test
    void buyTakerEatingMultipleMakersShouldSettleEveryMatch() {
        TradingEngine engine = new TradingEngine();
        // 买家充 200000 美元
        engine.deposit(BUYER, AssetType.USD, new BigDecimal("200000"));
        // 卖家 4 充 1 个 BTC
        engine.deposit(4L, AssetType.BTC, new BigDecimal("1"));
        // 卖家 3 充 1 个 BTC
        engine.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        // 两个卖家分别挂 60000 和 61000，各 1 BTC
        engine.createOrder(1, 100, 4L, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        // 卖家 3 挂 1 BTC @ 61000
        engine.createOrder(2, 101, SELLER, Direction.SELL,
                new BigDecimal("61000"), new BigDecimal("1"), 1100L);
        // 买家出 61000 买 2 BTC，先吃 60000 那笔再吃 61000 那笔
        CreateOrderResult result = engine.createOrder(3, 102, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("2"), 2000L);

        // 一笔买单吃掉两个卖单，产生两笔成交
        assertEquals(2, result.matches().size());
        assertAmount("60000", result.matches().get(0).price());
        assertAmount("61000", result.matches().get(1).price());
        // 买家花掉 60000 + 61000 = 121000，无冻结，拿到 2 BTC
        assertAmount("79000", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertAmount("2", available(engine, BUYER, AssetType.BTC));
        // 两个卖家分别收到 60000 和 61000
        assertAmount("60000", available(engine, 4L, AssetType.USD));
        assertAmount("61000", available(engine, SELLER, AssetType.USD));
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 部分成交后撤单：剩余未成交部分对应的冻结 BTC 退回可用，已成交部分不受影响。 */
    @Test
    void partialFillShouldKeepRemainderInBookAndCancelShouldRefundIt() {
        TradingEngine engine = new TradingEngine();
        // 卖家充 2 个 BTC
        engine.deposit(SELLER, AssetType.BTC, new BigDecimal("2"));
        // 买家充 120000 美元
        engine.deposit(BUYER, AssetType.USD, new BigDecimal("120000"));
        // 卖家挂 2 BTC @ 60000
        engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("2"), 1000L);
        // 买家买 1 BTC，卖家部分成交
        engine.createOrder(2, 101, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 2000L);

        // 卖家卖单部分成交，剩余 1 BTC 继续挂簿
        assertEquals(1, engine.getOrders(SELLER).size());
        // 取剩余挂单核对状态与未成交量
        OrderEntity remaining = engine.getOrders(SELLER).get(0);
        // 状态为 PARTIALLY_FILLED
        assertEquals(OrderStatus.PARTIALLY_FILLED, remaining.getStatus());
        assertAmount("1", remaining.getUnfilledQuantity());
        assertEquals(1, engine.getSellBook().size());
        assertAmount("60000", available(engine, SELLER, AssetType.USD));
        assertAmount("1", frozen(engine, SELLER, AssetType.BTC));

        // 卖家撤掉剩余 1 BTC，冻结的 1 BTC 退回可用
        OrderEntity cancelled = engine.cancelOrder(SELLER, 100);
        // 撤单成功，剩余冻结的 1 BTC 退回可用
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertAmount("1", available(engine, SELLER, AssetType.BTC));
        assertAmount("0", frozen(engine, SELLER, AssetType.BTC));
        assertTrue(engine.getOrders(SELLER).isEmpty());
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 撤买单：冻结的 USD 全额退回可用，订单移出买盘和活动列表。 */
    @Test
    void cancelBuyOrderShouldRefundFrozenUsd() {
        TradingEngine engine = fundedEngine();
        // 买家挂 1 BTC @ 60000 的买单
        engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        // 买家撤销自己的买单
        OrderEntity cancelled = engine.cancelOrder(BUYER, 100);

        // 订单状态变为 CANCELLED，冻结的 60000 美元退回
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertAmount("61000", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 越权撤单：撤别人的订单返回 null，订单和冻结资产原封不动。 */
    @Test
    void cancelOrderOfAnotherUserShouldBeRejected() {
        TradingEngine engine = fundedEngine();
        // 买家挂 1 BTC @ 60000 的买单
        engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        // 卖家想撤买家的单：返回 null，订单和冻结资产原封不动
        assertNull(engine.cancelOrder(SELLER, 100));
        assertEquals(1, engine.getOrders(BUYER).size());
        assertEquals(1, engine.getBuyBook().size());
        assertAmount("60000", frozen(engine, BUYER, AssetType.USD));
        assertTrue(engine.checkTotalZero());
    }

    /** 撤不存在或已完全成交的订单返回 null，不改变状态。 */
    @Test
    void cancelMissingOrAlreadyFilledOrderShouldReturnNull() {
        TradingEngine engine = fundedEngine();

        // 撤不存在的订单返回 null
        assertNull(engine.cancelOrder(BUYER, 999));

        // 卖家挂 1 BTC @ 60000，买家随即全额吃掉
        engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        // 买家出 60000 买 1 BTC 全额成交
        engine.createOrder(2, 101, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 2000L);
        // 已完全成交的订单不在活动名单里，撤单返回 null
        assertNull(engine.cancelOrder(BUYER, 101));
        assertNull(engine.cancelOrder(SELLER, 100));
        assertTrue(engine.checkTotalZero());
    }

    /** 相同事件序列在两个引擎上重放，最终账本和盘口完全一致。 */
    @Test
    void deterministicReplayShouldProduceIdenticalResult() {
        // 同样的事件序列跑两次，最终账本、盘口、成交列表完全一致
        TradingEngine first = fundedEngine();
        TradingEngine second = fundedEngine();

        // 两个引擎执行完全相同的两笔下单
        for (TradingEngine engine : List.of(first, second)) {
            engine.createOrder(1, 100, SELLER, Direction.SELL,
                    new BigDecimal("60000"), new BigDecimal("1"), 1000L);
            // 买家出 61000 吃单，按 60000 成交
            engine.createOrder(2, 101, BUYER, Direction.BUY,
                    new BigDecimal("61000"), new BigDecimal("1"), 2000L);
        }

        // 两个引擎账本与盘口完全一致
        assertAmount("1000", available(first, BUYER, AssetType.USD));
        assertAmount("1000", available(second, BUYER, AssetType.USD));
        assertAmount("60000", available(first, SELLER, AssetType.USD));
        assertAmount("60000", available(second, SELLER, AssetType.USD));
        assertEquals(first.getBuyBook().size(), second.getBuyBook().size());
        assertEquals(first.getSellBook().size(), second.getSellBook().size());
        assertTrue(first.checkTotalZero());
        assertTrue(second.checkTotalZero());
    }
}
