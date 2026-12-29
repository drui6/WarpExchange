package com.warpexchange.engine;

// 断言：相等 / 非空 / 为空 / 同一实例 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 公共模型：资产类型、买卖方向、订单实体、订单状态
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
// 金额类型
import java.math.BigDecimal;
// 列表容器
import java.util.List;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

/**
 * 订单系统单元测试：下单冻结、双索引登记、移除订单和撤单解冻流程。
 */
class OrderServiceTest {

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
    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but was " + actual);
    }

    /** 买单：冻结价格 × 数量 的 USD，并同时登记进订单 ID 和用户 ID 两个索引。 */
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

    /** 卖单：冻结数量个 BTC，不动 USD。 */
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

    /** 冻结失败时下单返回 null，不登记订单也不扣资产。 */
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

    /** 按用户查订单只返回该用户的订单，且返回不可变列表。 */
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

    /** 全量档案保留已撤销订单，按创建时间倒序且只返回指定用户。 */
    @Test
    void getAllOrdersShouldKeepCancelledOrdersInReverseCreatedOrder() {
        AssetService assetService = new AssetService();
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("500000"));
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        OrderService orderService = new OrderService(assetService);

        OrderEntity first = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("1"), 100L);
        OrderEntity second = orderService.createOrder(2L, 1002L, BUYER, Direction.BUY,
                new BigDecimal("40000"), new BigDecimal("1"), 300L);
        OrderEntity third = orderService.createOrder(3L, 1003L, BUYER, Direction.BUY,
                new BigDecimal("30000"), new BigDecimal("1"), 200L);
        OrderEntity sellerOrder = orderService.createOrder(4L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 250L);

        // 撤销第一笔：活动名单移除，但档案里必须还在
        first.cancel();
        orderService.removeOrder(first);

        assertEquals(2, orderService.getOrders(BUYER).size());
        List<OrderEntity> history = orderService.getAllOrders(BUYER);
        assertEquals(3, history.size());
        assertSame(second, history.get(0));
        assertSame(third, history.get(1));
        assertSame(first, history.get(2));
        assertEquals(OrderStatus.CANCELLED, history.get(2).getStatus());
        // 其他用户只能看到自己的档案
        assertEquals(1, orderService.getAllOrders(SELLER).size());
        assertSame(sellerOrder, orderService.getAllOrders(SELLER).get(0));
        assertTrue(orderService.getAllOrders(999L).isEmpty());
    }

    /** 移除订单同步清两个索引，重复移除抛异常暴露状态异常。 */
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

    /** 全额撤买单：改状态、解冻全部冻结 USD、移出活动订单双索引。 */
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

    /** 部分成交后撤单：只解冻剩余未成交部分对应的冻结资金。 */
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
