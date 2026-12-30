package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向、订单状态
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderStatus;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为假 / 非空 / 为真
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

    /** 全额成交：买家按 Maker 价成交并退差价，卖家得钱，盘口和活动订单清空。 */
    @Test
    void fullMatchWithRefund() {
        TradingEngine engine = new TradingEngine();
        // 卖家充 1 个 BTC
        engine.deposit(3, AssetType.BTC, bd("1"));
        // 买家充 61000 美元
        engine.deposit(2, AssetType.USD, bd("61000"));

        // 卖家先挂单：60000 卖 1 个 BTC，没对手，挂进卖盘
        var sell = engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("1"), 1000);
        // 卖单挂簿成功，无成交
        assertTrue(sell.success());
        assertTrue(sell.matches().isEmpty());
        assertEquals(1, engine.getSellBook().size());

        // 买家出价 61000 吃单：按卖家价格 60000 成交，差额 1000 退回
        var buy = engine.createOrder(2, 2, 2, Direction.BUY, bd("61000"), bd("1"), 2000);
        // 买单吃单成功，产生一笔成交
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

    /** 历史订单：完全成交和撤销的订单都保留，按创建时间倒序。 */
    @Test
    void getAllOrdersShouldIncludeFilledAndCancelledOrders() {
        TradingEngine engine = new TradingEngine();
        // 卖家充 1 个 BTC
        engine.deposit(3, AssetType.BTC, bd("1"));
        // 买家充 100000 美元
        engine.deposit(2, AssetType.USD, bd("100000"));

        // 卖家挂 1 BTC，买家吃单全额成交
        engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("1"), 1000);
        // 买家出 61000 吃单，按 60000 全额成交
        engine.createOrder(2, 2, 2, Direction.BUY, bd("61000"), bd("1"), 2000);
        // 买家再挂一笔低价买单后撤销
        engine.createOrder(3, 3, 2, Direction.BUY, bd("50000"), bd("0.1"), 3000);
        // 撤掉低价买单，活动订单清空但档案保留
        assertNotNull(engine.cancelOrder(2, 3));

        assertTrue(engine.getOrders(2).isEmpty());
        // 买家档案含撤销单和成交单，按创建时间倒序
        var buyerHistory = engine.getAllOrders(2);
        // 档案共两笔
        assertEquals(2, buyerHistory.size());
        assertEquals(3L, buyerHistory.get(0).getOrderId());
        assertEquals(OrderStatus.CANCELLED, buyerHistory.get(0).getStatus());
        assertEquals(2L, buyerHistory.get(1).getOrderId());
        assertEquals(OrderStatus.FULLY_FILLED, buyerHistory.get(1).getStatus());

        // 卖家档案只有一笔成交单
        var sellerHistory = engine.getAllOrders(3);
        // 档案共一笔
        assertEquals(1, sellerHistory.size());
        assertEquals(OrderStatus.FULLY_FILLED, sellerHistory.get(0).getStatus());
        assertTrue(engine.getAllOrders(999L).isEmpty());
        assertTrue(engine.checkTotalZero());
    }

    /** 价格不交叉时双方挂簿，随后各自撤单，冻结资产全额退回。 */
    @Test
    void noMatchThenCancel() {
        TradingEngine engine = new TradingEngine();
        // 卖家充 1 个 BTC
        engine.deposit(3, AssetType.BTC, bd("1"));
        // 买家充 59000 美元
        engine.deposit(2, AssetType.USD, bd("59000"));

        // 卖 60000，买只出 59000，价格不交叉，双方都挂簿
        engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("1"), 1000);
        // 买家出 59000 挂买单，与卖单不交叉
        var buy = engine.createOrder(2, 2, 2, Direction.BUY, bd("59000"), bd("1"), 2000);
        // 价格不交叉，双方都挂簿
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

    /** 部分成交：卖单成交一部分后剩余部分继续挂簿，状态为 PARTIALLY_FILLED。 */
    @Test
    void partialFill() {
        TradingEngine engine = new TradingEngine();
        // 卖家充 2 个 BTC
        engine.deposit(3, AssetType.BTC, bd("2"));
        // 买家充 60000 美元
        engine.deposit(2, AssetType.USD, bd("60000"));

        // 卖家挂 2 个，买家只买 1 个：卖单部分成交，剩 1 个继续挂簿
        var sell = engine.createOrder(1, 1, 3, Direction.SELL, bd("60000"), bd("2"), 1000);
        // 买家出 60000 买 1 个，卖单部分成交
        var buy = engine.createOrder(2, 2, 2, Direction.BUY, bd("60000"), bd("1"), 2000);
        // 产生一笔成交，卖单剩 1 个继续挂簿
        assertEquals(1, buy.matches().size());
        assertEquals(OrderStatus.PARTIALLY_FILLED, sell.order().getStatus());
        assertEquals(0, bd("1").compareTo(sell.order().getUnfilledQuantity()));
        assertEquals(1, engine.getSellBook().size());

        assertAvailable(engine, 2, AssetType.BTC, "1");
        assertAvailable(engine, 3, AssetType.USD, "60000");
        assertTrue(engine.checkTotalZero());
    }

    /** 余额不足下单失败：返回 success=false，不产生订单也不改资产。 */
    @Test
    void insufficientBalanceFails() {
        TradingEngine engine = new TradingEngine();
        // 没充值就下单：冻结失败，下单失败，不产生订单
        var buy = engine.createOrder(1, 1, 2, Direction.BUY, bd("60000"), bd("1"), 1000);
        // 下单失败：不产生订单也不改资产
        assertFalse(buy.success());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.checkTotalZero());
    }
}
