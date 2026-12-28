package com.warpexchange.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderServiceTest {

    private static final long BUYER = 2L;
    private static final long SELLER = 3L;

    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but was " + actual);
    }

    @Test
    void createBuyOrderShouldFreezeUsdAndRegisterInBothIndexes() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("10000"));
        OrderService orderService = new OrderService(assetService);

        // 买单：60000 USD/BTC 买 0.1 BTC，冻结 6000 USD
        OrderEntity order = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("0.1"), 1720000000000L);

        assertNotNull(order);
        assertEquals(1001L, order.getOrderId());
        assertEquals(1L, order.getSequenceId());
        assertEquals(OrderStatus.OPEN, order.getStatus());

        // 买单冻 USD：可用剩 4000，冻结 6000
        assertAmount("4000", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("6000", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.BTC).getFrozen());

        // 两个索引都能查到同一份订单对象
        assertSame(order, orderService.getOrder(1001L));
        List<OrderEntity> userList = orderService.getOrders(BUYER);
        assertEquals(1, userList.size());
        assertSame(order, userList.get(0));

        // 无单用户返回空列表而非 null；不存在的订单 ID 返回 null
        assertTrue(orderService.getOrders(999L).isEmpty());
        assertNull(orderService.getOrder(999999L));
        assertTrue(assetService.checkTotalZero());
    }

    @Test
    void createSellOrderShouldFreezeBtcInsteadOfUsd() {
        AssetService assetService = new AssetService();
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        OrderService orderService = new OrderService(assetService);

        OrderEntity sell = orderService.createOrder(2L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("65000"), new BigDecimal("0.4"), 1720000000000L);

        assertNotNull(sell);
        assertAmount("0.6", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertAmount("0.4", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());
        // 卖单不应冻结或动用 USD
        assertAmount("0", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.USD).getFrozen());
        assertTrue(assetService.checkTotalZero());
    }

    @Test
    void createOrderShouldReturnNullAndRegisterNothingWhenFreezeFails() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("100"));
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        OrderService orderService = new OrderService(assetService);

        // 买家只有 100 USD，买 0.1 BTC（需 6000 USD）冻结失败
        OrderEntity buyFail = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("0.1"), 0L);
        assertNull(buyFail);

        // 卖家只有 1 BTC，卖 2 BTC 冻结失败
        OrderEntity sellFail = orderService.createOrder(2L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("2"), 0L);
        assertNull(sellFail);

        assertNull(orderService.getOrder(1001L));
        assertNull(orderService.getOrder(2001L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(orderService.getOrders(SELLER).isEmpty());

        // 冻结失败不应扣掉用户一分钱
        assertAmount("100", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("1", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());
        assertTrue(assetService.checkTotalZero());
    }

    @Test
    void getOrdersShouldOnlyReturnOrdersOfRequestedUserAndBeImmutable() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("500000"));
        OrderService orderService = new OrderService(assetService);

        OrderEntity o1 = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("1"), 1L);
        OrderEntity o2 = orderService.createOrder(2L, 1002L, BUYER, Direction.BUY,
                new BigDecimal("40000"), new BigDecimal("1"), 2L);

        List<OrderEntity> orders = orderService.getOrders(BUYER);
        assertEquals(2, orders.size());
        assertTrue(orders.contains(o1) && orders.contains(o2));
        assertTrue(orders.stream().allMatch(o -> o.getUserId() == BUYER));

        // 返回的是不可变副本，外部不能往里增删篡改内部索引
        assertThrows(UnsupportedOperationException.class, () -> orders.add(o1));
        assertEquals(2, orderService.getOrders(BUYER).size());
    }

    @Test
    void removeOrderShouldCleanBothIndexesAndRejectDoubleRemoval() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("500000"));
        OrderService orderService = new OrderService(assetService);

        OrderEntity o1 = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("1"), 1L);
        OrderEntity o2 = orderService.createOrder(2L, 1002L, BUYER, Direction.BUY,
                new BigDecimal("40000"), new BigDecimal("1"), 2L);

        orderService.removeOrder(o1);
        assertNull(orderService.getOrder(1001L));
        assertSame(o2, orderService.getOrder(1002L));
        List<OrderEntity> remaining = orderService.getOrders(BUYER);
        assertEquals(1, remaining.size());
        assertSame(o2, remaining.get(0));

        // 重复移除同一份订单属于状态异常，应抛 IllegalStateException
        assertThrows(IllegalStateException.class, () -> orderService.removeOrder(o1));

        orderService.removeOrder(o2);
        assertNull(orderService.getOrder(1002L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(assetService.checkTotalZero());
    }

    @Test
    void fullCancelFlowShouldUnfreezeAssetAndRemoveFromActiveOrders() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        OrderService orderService = new OrderService(assetService);

        OrderEntity order = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("1"), 1L);
        assertNotNull(order);
        assertAmount("61000", assetService.getAsset(BUYER, AssetType.USD).getFrozen());

        // 撤单三件套：改订单状态 + 解冻剩余冻结资金 + 从活动订单双索引移除
        // 注意：买单未成交量是 BTC 个数，解冻 USD 金额必须乘回价格（price × unfilledQuantity）
        order.cancel();
        assertTrue(assetService.unfreeze(BUYER, AssetType.USD,
                order.getPrice().multiply(order.getUnfilledQuantity())));
        orderService.removeOrder(order);

        assertEquals(OrderStatus.CANCELLED, order.getStatus());
        assertNull(orderService.getOrder(1001L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertAmount("61000", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertTrue(assetService.checkTotalZero());
    }

    @Test
    void partialFillThenCancelShouldSettleAndReleaseOnlyRemainingFrozen() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        OrderService orderService = new OrderService(assetService);

        // 买家挂 61000 买 1 BTC（冻 61000 USD），卖家挂 1 BTC（冻 1 BTC）
        OrderEntity buyOrder = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("1"), 1L);
        OrderEntity sellOrder = orderService.createOrder(2L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("61000"), new BigDecimal("1"), 2L);
        assertNotNull(buyOrder);
        assertNotNull(sellOrder);

        // 先成交 0.4 BTC：买家冻结栏出 24400 USD 给卖家可用，卖家冻结栏出 0.4 BTC 给买家可用
        buyOrder.fill(new BigDecimal("0.4"));
        sellOrder.fill(new BigDecimal("0.4"));
        assertTrue(assetService.payFrozenToAvailable(BUYER, SELLER, AssetType.USD, new BigDecimal("24400")));
        assertTrue(assetService.payFrozenToAvailable(SELLER, BUYER, AssetType.BTC, new BigDecimal("0.4")));
        assertTrue(orderService.getOrders(BUYER).size() == 1);

        // 剩余 0.6 BTC 撤单：订单状态改取消，剩余冻结资金 61000 × 0.6 = 36600 USD 解冻，移出双索引
        buyOrder.cancel();
        assertTrue(assetService.unfreeze(BUYER, AssetType.USD,
                buyOrder.getPrice().multiply(buyOrder.getUnfilledQuantity())));
        orderService.removeOrder(buyOrder);

        assertEquals(OrderStatus.CANCELLED, buyOrder.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, sellOrder.getStatus());
        assertNull(orderService.getOrder(1001L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertSame(sellOrder, orderService.getOrder(2001L));

        // 买家最终：36600 USD 可用 + 0.4 BTC；卖家最终：24400 USD 可用 + 0.6 BTC 可用（0.4 BTC 仍在冻结栏，对应未成交卖单）
        assertAmount("36600", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("0.4", assetService.getAsset(BUYER, AssetType.BTC).getAvailable());
        assertAmount("24400", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0.6", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());
        assertTrue(assetService.checkTotalZero());
    }
}
