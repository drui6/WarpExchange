package com.warpexchange.common;

// 断言：相等 / 抛异常
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// 金额类型
import java.math.BigDecimal;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

/**
 * 订单实体单元测试：构造校验、成交扣减、状态流转和撤单限制。
 */
class OrderEntityTest {

    /**
     * 构造一笔测试用买单。
     *
     * @param price    价格字符串
     * @param quantity 数量字符串
     * @return 新订单
     */
    private OrderEntity newBuyOrder(String price, String quantity) {
        return new OrderEntity(1001L, 1L, 42L, Direction.BUY,
                new BigDecimal(price), new BigDecimal(quantity), 1720000000000L);
    }

    /** 新订单初始状态为 OPEN，未成交量等于总数量。 */
    @Test
    void constructorShouldInitializeOpenOrderWithFullUnfilledQuantity() {
        // 构造一笔买单
        OrderEntity order = newBuyOrder("50000.00", "1.500");

        // 断言订单各字段与初始状态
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

    /** 方向、价格、数量任一为 null 都拒绝构造。 */
    @Test
    void constructorShouldRejectNullFields() {
        // 方向、价格、数量分别为 null 都抛异常
        assertThrows(NullPointerException.class, () -> new OrderEntity(
                1L, 1L, 1L, null, new BigDecimal("1"), new BigDecimal("1"), 0L));
        assertThrows(NullPointerException.class, () -> new OrderEntity(
                1L, 1L, 1L, Direction.BUY, null, new BigDecimal("1"), 0L));
        assertThrows(NullPointerException.class, () -> new OrderEntity(
                1L, 1L, 1L, Direction.BUY, new BigDecimal("1"), null, 0L));
    }

    /** 价格或数量必须大于 0。 */
    @Test
    void constructorShouldRejectNonPositivePriceOrQuantity() {
        // 价格为 0、负数或数量为 0、负数都抛异常
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("0", "1"));
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("-50000", "1"));
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("50000", "0"));
        assertThrows(IllegalArgumentException.class, () -> newBuyOrder("50000", "-0.1"));
    }

    /** 部分成交扣减未成交量并置为 PARTIALLY_FILLED，全部成交后置为 FULLY_FILLED。 */
    @Test
    void partialFillShouldReduceUnfilledQuantityAndSetPartiallyFilled() {
        // 构造 2 BTC 买单
        OrderEntity order = newBuyOrder("50000", "2.0");

        // 先成交 0.5
        order.fill(new BigDecimal("0.5"));

        // 断言状态变为部分成交、未成交量剩 1.5
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.getStatus());
        assertEquals(0, new BigDecimal("1.5").compareTo(order.getUnfilledQuantity()));
        assertEquals(0, new BigDecimal("2.0").compareTo(order.getQuantity()));

        // 再成交 1.5，全部成交
        order.fill(new BigDecimal("1.5"));
        // 断言状态变为全部成交、未成交量归零
        assertEquals(OrderStatus.FULLY_FILLED, order.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(order.getUnfilledQuantity()));
    }

    /** 一次性全部成交也置为 FULLY_FILLED。 */
    @Test
    void fullFillInOneShotShouldSetFullyFilled() {
        // 构造 1.25 BTC 买单
        OrderEntity order = newBuyOrder("50000", "1.25");
        // 一次性全部成交
        order.fill(new BigDecimal("1.25"));
        // 断言状态为全部成交且未成交量归零
        assertEquals(OrderStatus.FULLY_FILLED, order.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(order.getUnfilledQuantity()));
    }

    /** 成交数量为零、负数、超过剩余量或 null 时拒绝且状态不变。 */
    @Test
    void fillShouldRejectZeroNegativeAndExcessiveQuantityWithoutChangingState() {
        // 构造 1 BTC 买单
        OrderEntity order = newBuyOrder("50000", "1.0");

        // 零、负数、超额、null 都拒绝
        assertThrows(IllegalArgumentException.class, () -> order.fill(BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> order.fill(new BigDecimal("-0.5")));
        assertThrows(IllegalArgumentException.class, () -> order.fill(new BigDecimal("1.01")));
        assertThrows(NullPointerException.class, () -> order.fill(null));

        // 断言状态与未成交量不变
        assertEquals(OrderStatus.OPEN, order.getStatus());
        assertEquals(0, new BigDecimal("1.0").compareTo(order.getUnfilledQuantity()));

        // 超过剩余可成交量时同样拒绝（先成交 0.8 剩 0.2，再成交 0.3 应失败）
        order.fill(new BigDecimal("0.8"));
        // 再成交 0.3 超过剩余量应拒绝
        assertThrows(IllegalArgumentException.class, () -> order.fill(new BigDecimal("0.3")));
        // 断言状态为部分成交、未成交量仍为 0.2
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.getStatus());
        assertEquals(0, new BigDecimal("0.2").compareTo(order.getUnfilledQuantity()));
    }

    /** 挂单和部分成交的订单都可以撤销，状态变为 CANCELLED 且未成交量保留。 */
    @Test
    void cancelShouldSetCancelledForOpenOrPartiallyFilledOrder() {
        // 构造一笔挂单
        OrderEntity openOrder = newBuyOrder("50000", "1.0");
        // 撤销挂单
        openOrder.cancel();
        // 状态变为已撤销
        assertEquals(OrderStatus.CANCELLED, openOrder.getStatus());

        // 部分成交后再撤销
        OrderEntity partialOrder = newBuyOrder("50000", "1.0");
        // 先成交 0.4
        partialOrder.fill(new BigDecimal("0.4"));
        // 撤销剩余 0.6
        partialOrder.cancel();
        // 断言状态为已撤销、未成交量保留 0.6
        assertEquals(OrderStatus.CANCELLED, partialOrder.getStatus());
        assertEquals(0, new BigDecimal("0.6").compareTo(partialOrder.getUnfilledQuantity()));
    }

    /** 已完全成交的订单不能撤销，抛异常且状态不变。 */
    @Test
    void cancelShouldThrowWhenOrderIsAlreadyFullyFilled() {
        // 构造并全部成交
        OrderEntity order = newBuyOrder("50000", "1.0");
        // 成交 1.0 全部成交
        order.fill(new BigDecimal("1.0"));

        // 已完全成交再撤单抛异常
        assertThrows(IllegalStateException.class, order::cancel);
        // 状态保持全部成交
        assertEquals(OrderStatus.FULLY_FILLED, order.getStatus());
    }
}
