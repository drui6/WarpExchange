package com.warpexchange.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CommonEnumsTest {

    @Test
    void directionShouldOnlyContainBuyAndSellInOrder() {
        Direction[] values = Direction.values();
        assertEquals(2, values.length);
        assertEquals(Direction.BUY, values[0]);
        assertEquals(Direction.SELL, values[1]);
        assertEquals(Direction.BUY, Direction.valueOf("BUY"));
        assertEquals(Direction.SELL, Direction.valueOf("SELL"));
        assertThrows(IllegalArgumentException.class, () -> Direction.valueOf("HOLD"));
    }

    @Test
    void orderStatusShouldContainAllLifecycleStatesInOrder() {
        OrderStatus[] values = OrderStatus.values();
        assertEquals(4, values.length);
        assertEquals(OrderStatus.OPEN, values[0]);
        assertEquals(OrderStatus.PARTIALLY_FILLED, values[1]);
        assertEquals(OrderStatus.FULLY_FILLED, values[2]);
        assertEquals(OrderStatus.CANCELLED, values[3]);
        assertEquals(OrderStatus.PARTIALLY_FILLED, OrderStatus.valueOf("PARTIALLY_FILLED"));
        assertThrows(IllegalArgumentException.class, () -> OrderStatus.valueOf("FILLED"));
    }

    @Test
    void assetTypeShouldOnlyContainUsdAndBtc() {
        AssetType[] values = AssetType.values();
        assertEquals(2, values.length);
        assertEquals(AssetType.USD, values[0]);
        assertEquals(AssetType.BTC, values[1]);
        assertEquals(AssetType.USD, AssetType.valueOf("USD"));
        assertEquals(AssetType.BTC, AssetType.valueOf("BTC"));
        assertThrows(IllegalArgumentException.class, () -> AssetType.valueOf("USDT"));
    }
}
