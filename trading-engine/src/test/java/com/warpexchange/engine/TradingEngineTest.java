package com.warpexchange.engine;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交易引擎端到端测试：验证下单、撮合、清算、撤单整条链。
 *
 * <p>用户 2 是买家，用户 3 是卖家。
 */
class TradingEngineTest {

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    /** 断言用户某资产的可用余额。 */
    private static void assertAvailable(TradingEngine engine, long userId,
                                        AssetType type, String expected) {
        BigDecimal actual = engine.getAssets(userId).get(type).getAvailable();
        assertEquals(0, bd(expected).compareTo(actual),
                "user " + userId + " " + type + " expected " + expected + " but was " + actual);
    }

    @Test
    void fullMatchWithRefund() {
        TradingEngine engine = new TradingEngine();
        engine.deposit(3, AssetType.BTC, bd("1"));
        engine.deposit(2, AssetType.USD, bd("61000"));

        // 卖家先挂单：60000 卖 1 个 BTC，没对手，挂进卖盘
        var sell = engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("1"), 1000);
        assertTrue(sell.success());
        assertTrue(sell.matches().isEmpty());
        assertEquals(1, engine.getSellBook().size());

        // 买家出价 61000 吃单：按卖家价格 60000 成交，差额 1000 退回
        var buy = engine.createOrder(2, 2, 2, Direction.BUY, bd("61000"), bd("1"), 2000);
        assertTrue(buy.success());
        assertEquals(1, buy.matches().size());
        assertEquals(0, bd("60000").compareTo(buy.matches().get(0).price()));
        assertEquals(OrderStatus.FULLY_FILLED, buy.order().getStatus());

        // 验账：买家剩 1000 美元和 1 个 BTC，卖家得 60000 美元
        assertAvailable(engine, 2, AssetType.USD, "1000");
        assertAvailable(engine, 2, AssetType.BTC, "1");
        assertAvailable(engine, 3, AssetType.USD, "60000");
        assertAvailable(engine, 3, AssetType.BTC, "0");
        // 订单簿清空，活动订单清空，对账为零
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.getOrders(2).isEmpty());
        assertTrue(engine.getOrders(3).isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void noMatchThenCancel() {
        TradingEngine engine = new TradingEngine();
        engine.deposit(3, AssetType.BTC, bd("1"));
        engine.deposit(2, AssetType.USD, bd("59000"));

        // 卖 60000，买只出 59000，价格不交叉，双方都挂簿
        engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("1"), 1000);
        var buy = engine.createOrder(2, 2, 2, Direction.BUY, bd("59000"), bd("1"), 2000);
        assertTrue(buy.matches().isEmpty());
        assertEquals(1, engine.getBuyBook().size());
        assertEquals(1, engine.getSellBook().size());
        // 买家钱全冻结，可用为 0
        assertAvailable(engine, 2, AssetType.USD, "0");

        // 买家撤单：钱解冻退回，买盘清空
        assertNotNull(engine.cancelOrder(2, 2));
        assertAvailable(engine, 2, AssetType.USD, "59000");
        assertTrue(engine.getBuyBook().isEmpty());

        // 卖家撤单：币解冻退回
        assertNotNull(engine.cancelOrder(3, 1));
        assertAvailable(engine, 3, AssetType.BTC, "1");
        assertTrue(engine.getSellBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void partialFill() {
        TradingEngine engine = new TradingEngine();
        engine.deposit(3, AssetType.BTC, bd("2"));
        engine.deposit(2, AssetType.USD, bd("60000"));

        // 卖家挂 2 个，买家只买 1 个：卖单部分成交，剩 1 个继续挂簿
        var sell = engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("2"), 1000);
        var buy = engine.createOrder(2, 2, 2, Direction.BUY, bd("60000"), bd("1"), 2000);
        assertEquals(1, buy.matches().size());
        assertEquals(OrderStatus.PARTIALLY_FILLED, sell.order().getStatus());
        assertEquals(0, bd("1").compareTo(sell.order().getUnfilledQuantity()));
        assertEquals(1, engine.getSellBook().size());

        assertAvailable(engine, 2, AssetType.BTC, "1");
        assertAvailable(engine, 3, AssetType.USD, "60000");
        assertTrue(engine.checkTotalZero());
    }

    @Test
    void insufficientBalanceFails() {
        TradingEngine engine = new TradingEngine();
        // 没充值就下单：冻结失败，下单失败，不产生订单
        var buy = engine.createOrder(1, 1, 2, Direction.BUY, bd("60000"), bd("1"), 1000);
        assertFalse(buy.success());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }
}
