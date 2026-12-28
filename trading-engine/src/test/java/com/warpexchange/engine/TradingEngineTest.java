package com.warpexchange.engine;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
import com.warpexchange.engine.TradingEngine.CreateOrderResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交易引擎门面集成测试：从充值、下单、撮合、清算到撤单的全链路。
 *
 * <p>用户 2 是买家，用户 3 是卖家，交易对 BTC/USD。
 */
class TradingEngineTest {

    private static final long BUYER = 2L;
    private static final long SELLER = 3L;

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }

    private static BigDecimal available(TradingEngine engine, long userId, AssetType type) {
        return engine.getAssets(userId).get(type).getAvailable();
    }

    private static BigDecimal frozen(TradingEngine engine, long userId, AssetType type) {
        return engine.getAssets(userId).get(type).getFrozen();
    }

    /** 建一个买家充值 61000 USD、卖家充值 1 BTC 的引擎。 */
    private static TradingEngine fundedEngine() {
        TradingEngine engine = new TradingEngine();
        assertTrue(engine.deposit(BUYER, AssetType.USD, new BigDecimal("61000")));
        assertTrue(engine.deposit(SELLER, AssetType.BTC, new BigDecimal("1")));
        return engine;
    }

    @Test
    void depositShouldIncreaseAvailableAndKeepLedgerBalanced() {
        TradingEngine engine = new TradingEngine();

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

    @Test
    void createOrderWithInsufficientBalanceShouldFailAndRegisterNothing() {
        TradingEngine engine = new TradingEngine();
        engine.deposit(BUYER, AssetType.USD, new BigDecimal("100"));

        CreateOrderResult result = engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        assertFalse(result.success());
        assertNull(result.order());
        assertTrue(result.matches().isEmpty());
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertAmount("100", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void restingBuyOrderShouldFreezeUsdAndQueueInBuyBook() {
        TradingEngine engine = fundedEngine();

        CreateOrderResult result = engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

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

    @Test
    void restingSellOrderShouldFreezeBtcAndQueueInSellBook() {
        TradingEngine engine = fundedEngine();

        CreateOrderResult result = engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        assertTrue(result.success());
        assertTrue(result.matches().isEmpty());
        assertAmount("0", available(engine, SELLER, AssetType.BTC));
        assertAmount("1", frozen(engine, SELLER, AssetType.BTC));
        assertEquals(1, engine.getSellBook().size());
        assertEquals(1, engine.getOrders(SELLER).size());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void buyTakerShouldMatchSellMakerAtMakerPriceAndRefundDifference() {
        TradingEngine engine = fundedEngine();
        // 卖家先挂 1 BTC @ 60000
        engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        // 买家出 61000 买 1 BTC，按卖家价 60000 成交，多冻的 1000 退回
        CreateOrderResult result = engine.createOrder(2, 101, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("1"), 2000L);

        assertTrue(result.success());
        assertEquals(1, result.matches().size());
        MatchResult match = result.matches().get(0);
        assertAmount("60000", match.price());
        assertAmount("1", match.quantity());
        assertEquals(OrderStatus.FULLY_FILLED, result.order().getStatus());

        // 买家：花掉 60000，退回 1000，拿到 1 BTC
        assertAmount("1000", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertAmount("1", available(engine, BUYER, AssetType.BTC));
        // 卖家：收到 60000 USD，BTC 已交出去
        assertAmount("60000", available(engine, SELLER, AssetType.USD));
        assertAmount("0", frozen(engine, SELLER, AssetType.BTC));
        // 双方订单都完全成交，活动名单和盘口都清空
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getOrders(SELLER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void sellTakerShouldMatchBuyMakerAtMakerPrice() {
        TradingEngine engine = fundedEngine();
        // 买家先挂 1 BTC @ 60000
        engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        // 卖家只要 59000 卖 1 BTC，按买家挂单价 60000 成交
        CreateOrderResult result = engine.createOrder(2, 101, SELLER, Direction.SELL,
                new BigDecimal("59000"), new BigDecimal("1"), 2000L);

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

    @Test
    void buyTakerEatingMultipleMakersShouldSettleEveryMatch() {
        TradingEngine engine = new TradingEngine();
        engine.deposit(BUYER, AssetType.USD, new BigDecimal("200000"));
        engine.deposit(4L, AssetType.BTC, new BigDecimal("1"));
        engine.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        // 两个卖家分别挂 60000 和 61000，各 1 BTC
        engine.createOrder(1, 100, 4L, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        engine.createOrder(2, 101, SELLER, Direction.SELL,
                new BigDecimal("61000"), new BigDecimal("1"), 1100L);
        // 买家出 61000 买 2 BTC，先吃 60000 那笔再吃 61000 那笔
        CreateOrderResult result = engine.createOrder(3, 102, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("2"), 2000L);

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

    @Test
    void partialFillShouldKeepRemainderInBookAndCancelShouldRefundIt() {
        TradingEngine engine = new TradingEngine();
        engine.deposit(SELLER, AssetType.BTC, new BigDecimal("2"));
        engine.deposit(BUYER, AssetType.USD, new BigDecimal("120000"));
        // 卖家挂 2 BTC @ 60000
        engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("2"), 1000L);
        // 买家买 1 BTC，卖家部分成交
        engine.createOrder(2, 101, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 2000L);

        assertEquals(1, engine.getOrders(SELLER).size());
        OrderEntity remaining = engine.getOrders(SELLER).get(0);
        assertEquals(OrderStatus.PARTIALLY_FILLED, remaining.getStatus());
        assertAmount("1", remaining.getUnfilledQuantity());
        assertEquals(1, engine.getSellBook().size());
        assertAmount("60000", available(engine, SELLER, AssetType.USD));
        assertAmount("1", frozen(engine, SELLER, AssetType.BTC));

        // 卖家撤掉剩余 1 BTC，冻结的 1 BTC 退回可用
        OrderEntity cancelled = engine.cancelOrder(SELLER, 100);
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertAmount("1", available(engine, SELLER, AssetType.BTC));
        assertAmount("0", frozen(engine, SELLER, AssetType.BTC));
        assertTrue(engine.getOrders(SELLER).isEmpty());
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void cancelBuyOrderShouldRefundFrozenUsd() {
        TradingEngine engine = fundedEngine();
        engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        OrderEntity cancelled = engine.cancelOrder(BUYER, 100);

        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertAmount("61000", available(engine, BUYER, AssetType.USD));
        assertAmount("0", frozen(engine, BUYER, AssetType.USD));
        assertTrue(engine.getOrders(BUYER).isEmpty());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void cancelOrderOfAnotherUserShouldBeRejected() {
        TradingEngine engine = fundedEngine();
        engine.createOrder(1, 100, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);

        // 卖家想撤买家的单：返回 null，订单和冻结资产原封不动
        assertNull(engine.cancelOrder(SELLER, 100));
        assertEquals(1, engine.getOrders(BUYER).size());
        assertEquals(1, engine.getBuyBook().size());
        assertAmount("60000", frozen(engine, BUYER, AssetType.USD));
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void cancelMissingOrAlreadyFilledOrderShouldReturnNull() {
        TradingEngine engine = fundedEngine();

        assertNull(engine.cancelOrder(BUYER, 999));

        engine.createOrder(1, 100, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 1000L);
        engine.createOrder(2, 101, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 2000L);
        // 已完全成交的订单不在活动名单里，撤单返回 null
        assertNull(engine.cancelOrder(BUYER, 101));
        assertNull(engine.cancelOrder(SELLER, 100));
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void deterministicReplayShouldProduceIdenticalResult() {
        // 同样的事件序列跑两次，最终账本、盘口、成交列表完全一致
        TradingEngine first = fundedEngine();
        TradingEngine second = fundedEngine();

        for (TradingEngine engine : List.of(first, second)) {
            engine.createOrder(1, 100, SELLER, Direction.SELL,
                    new BigDecimal("60000"), new BigDecimal("1"), 1000L);
            engine.createOrder(2, 101, BUYER, Direction.BUY,
                    new BigDecimal("61000"), new BigDecimal("1"), 2000L);
        }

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
