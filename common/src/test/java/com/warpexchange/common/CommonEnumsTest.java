package com.warpexchange.common;

// 断言：相等 / 抛异常
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// JUnit 测试注解
import org.junit.jupiter.api.Test;

/**
 * 公共枚举单元测试：验证买卖方向、订单状态、资产类型的取值和顺序。
 */
class CommonEnumsTest {

    /** 买卖方向只允许 BUY 和 SELL，顺序固定。 */
    @Test
    void directionShouldOnlyContainBuyAndSellInOrder() {
        // 枚举值固定为 BUY、SELL 两个且顺序不变
        Direction[] values = Direction.values();
        // 断言取值顺序与非法值被拒绝
        assertEquals(2, values.length);
        assertEquals(Direction.BUY, values[0]);
        assertEquals(Direction.SELL, values[1]);
        assertEquals(Direction.BUY, Direction.valueOf("BUY"));
        assertEquals(Direction.SELL, Direction.valueOf("SELL"));
        assertThrows(IllegalArgumentException.class, () -> Direction.valueOf("HOLD"));
    }

    /** 订单状态包含生命周期四个状态，顺序固定。 */
    @Test
    void orderStatusShouldContainAllLifecycleStatesInOrder() {
        // 枚举值固定为四个生命周期状态
        OrderStatus[] values = OrderStatus.values();
        // 断言状态顺序与非法值被拒绝
        assertEquals(4, values.length);
        assertEquals(OrderStatus.OPEN, values[0]);
        assertEquals(OrderStatus.PARTIALLY_FILLED, values[1]);
        assertEquals(OrderStatus.FULLY_FILLED, values[2]);
        assertEquals(OrderStatus.CANCELLED, values[3]);
        assertEquals(OrderStatus.PARTIALLY_FILLED, OrderStatus.valueOf("PARTIALLY_FILLED"));
        assertThrows(IllegalArgumentException.class, () -> OrderStatus.valueOf("FILLED"));
    }

    /** 资产类型只有 USD 和 BTC 两种。 */
    @Test
    void assetTypeShouldOnlyContainUsdAndBtc() {
        // 枚举值固定为 USD、BTC 两个
        AssetType[] values = AssetType.values();
        // 断言取值顺序与非法值被拒绝
        assertEquals(2, values.length);
        assertEquals(AssetType.USD, values[0]);
        assertEquals(AssetType.BTC, values[1]);
        assertEquals(AssetType.USD, AssetType.valueOf("USD"));
        assertEquals(AssetType.BTC, AssetType.valueOf("BTC"));
        assertThrows(IllegalArgumentException.class, () -> AssetType.valueOf("USDT"));
    }
}
