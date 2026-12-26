package com.warpexchange.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class OrderEntityTest {

    private OrderEntity newBuyOrder(String price, String quantity) {
        return new OrderEntity(1001L, 1L, 42L, Direction.BUY,
                new BigDecimal(price), new BigDecimal(quantity), 1720000000000L);
    }

    @Test
    void constructorShouldInitializeOpenOrderWithFullUnfilledQuantity() {
        OrderEntity order = newBuyOrder("50000.00", "1.500");

        assertEquals(1001L, order.getOrderId());
        assertEquals(1L, order.getSequenceId());
        assertEquals(42L, order.getUserId());
        assertEquals(Direction.BUY, order.getDirection());
        assertEquals(0, new BigDecimal("50000.00").compareTo(order.getPrice()));
        assertEquals(0, new BigDecimal("1.500").compareTo(order.getQuantity()));
        assertEquals(0, new BigDecimal("1.500").compareTo(order.getUnfilledQuantity()));
        assertEquals(OrderStatus.OPEN, order.getStatus());
        assertEquals(1720000000000L, order.getCreatedAt());
    }

    @Test
    void constructorShouldRejectNullFields() {
        assertThrows(NullPointerException.class, () -> new OrderEntity(
                1L, 1L, 1L, null, new BigDecimal("1"), new BigDecimal("1"), 0L));
        assertThrows(NullPointerException.class, () -> new OrderEntity(
                1L, 1L, 1L, Direction.BUY, null, new BigDecimal("1"), 0L));
        assertThrows(NullPointerException.class, () -> new OrderEntity(
                1L, 1L, 1L, Direction.BUY, new BigDecimal("1"), null, 0L));
    }

    @Test
    void constructorShouldRejectNonPositivePriceOrQuantity() {
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("0", "1"));
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("-50000", "1"));
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("50000", "0"));
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("50000", "-0.1"));
    }

    @Test
    void partialFillShouldReduceUnfilledQuantityAndSetPartiallyFilled() {
        OrderEntity order = newBuyOrder("50000", "2.0");

        order.fill(new BigDecimal("0.5"));

        assertEquals(OrderStatus.PARTIALLY_FILLED, order.getStatus());
        assertEquals(0, new BigDecimal("1.5").compareTo(order.getUnfilledQuantity()));
        assertEquals(0, new BigDecimal("2.0").compareTo(order.getQuantity()));

        order.fill(new BigDecimal("1.5"));
        assertEquals(OrderStatus.FULLY_FILLED, order.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(order.getUnfilledQuantity()));
    }

    @Test
    void fullFillInOneShotShouldSetFullyFilled() {
        OrderEntity order = newBuyOrder("50000", "1.25");
        order.fill(new BigDecimal("1.25"));
        assertEquals(OrderStatus.FULLY_FILLED, order.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(order.getUnfilledQuantity()));
    }

    @Test
    void fillShouldRejectZeroNegativeAndExcessiveQuantityWithoutChangingState() {
        OrderEntity order = newBuyOrder("50000", "1.0");

        assertThrows(IllegalArgumentException.class, () -> order.fill(BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> order.fill(new BigDecimal("-0.5")));
        assertThrows(IllegalArgumentException.class, () -> order.fill(new BigDecimal("1.01")));
        assertThrows(NullPointerException.class, () -> order.fill(null));

        assertEquals(OrderStatus.OPEN, order.getStatus());
        assertEquals(0, new BigDecimal("1.0").compareTo(order.getUnfilledQuantity()));

        // 超过剩余可成交量时同样拒绝（先成交 0.8 剩 0.2，再成交 0.3 应失败）
        order.fill(new BigDecimal("0.8"));
        assertThrows(IllegalArgumentException.class, () -> order.fill(new BigDecimal("0.3")));
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.getStatus());
        assertEquals(0, new BigDecimal("0.2").compareTo(order.getUnfilledQuantity()));
    }

    @Test
    void cancelShouldSetCancelledForOpenOrPartiallyFilledOrder() {
        OrderEntity openOrder = newBuyOrder("50000", "1.0");
        openOrder.cancel();
        assertEquals(OrderStatus.CANCELLED, openOrder.getStatus());

        OrderEntity partialOrder = newBuyOrder("50000", "1.0");
        partialOrder.fill(new BigDecimal("0.4"));
        partialOrder.cancel();
        assertEquals(OrderStatus.CANCELLED, partialOrder.getStatus());
        assertEquals(0, new BigDecimal("0.6").compareTo(partialOrder.getUnfilledQuantity()));
    }

    @Test
    void cancelShouldThrowWhenOrderIsAlreadyFullyFilled() {
        OrderEntity order = newBuyOrder("50000", "1.0");
        order.fill(new BigDecimal("1.0"));

        assertThrows(IllegalStateException.class, order::cancel);
        assertEquals(OrderStatus.FULLY_FILLED, order.getStatus());
    }
}
