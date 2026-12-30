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
        // 买家充 10000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("10000"));
        // 基于该资产系统构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买单：60000 USD/BTC 买 0.1 BTC，冻结 6000 USD
        OrderEntity order = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("0.1"), 1720000000000L);

        // 下单成功并返回订单对象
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
        // 按用户查活动订单，能查到刚下的单
        List<OrderEntity> userList = orderService.getOrders(BUYER);
        // 活动订单只有一笔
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
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 卖家挂 0.4 BTC @ 65000 的卖单
        OrderEntity sell = orderService.createOrder(2L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("65000"), new BigDecimal("0.4"), 1720000000000L);

        // 卖单创建成功，冻结 0.4 BTC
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
        // 买家只充 100 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("100"));
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买家只有 100 USD，买 0.1 BTC（需 6000 USD）冻结失败
        OrderEntity buyFail = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("0.1"), 0L);
        // 买单冻结失败，返回 null
        assertNull(buyFail);

        // 卖家只有 1 BTC，卖 2 BTC 冻结失败
        OrderEntity sellFail = orderService.createOrder(2L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("2"), 0L);
        // 卖单冻结失败，返回 null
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
        // 买家充 500000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("500000"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买家挂第一笔买单：1 BTC @ 50000
        OrderEntity o1 = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("1"), 1L);
        // 买家挂第二笔买单：1 BTC @ 40000
        OrderEntity o2 = orderService.createOrder(2L, 1002L, BUYER, Direction.BUY,
                new BigDecimal("40000"), new BigDecimal("1"), 2L);

        // 按用户查活动订单，两笔都在
        List<OrderEntity> orders = orderService.getOrders(BUYER);
        // 订单数量为 2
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
        // 买家充 500000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("500000"));
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买家第一笔：创建时间 100
        OrderEntity first = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("1"), 100L);
        // 买家第二笔：创建时间 300，排最前
        OrderEntity second = orderService.createOrder(2L, 1002L, BUYER, Direction.BUY,
                new BigDecimal("40000"), new BigDecimal("1"), 300L);
        // 买家第三笔：创建时间 200，排中间
        OrderEntity third = orderService.createOrder(3L, 1003L, BUYER, Direction.BUY,
                new BigDecimal("30000"), new BigDecimal("1"), 200L);
        // 卖家另挂一笔卖单，用于验证用户隔离
        OrderEntity sellerOrder = orderService.createOrder(4L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 250L);

        // 撤销第一笔：活动名单移除，但档案里必须还在
        first.cancel();
        // 把已撤销的订单移出活动名单
        orderService.removeOrder(first);

        // 活动名单只剩两笔
        assertEquals(2, orderService.getOrders(BUYER).size());
        // 档案保留三笔，按创建时间倒序
        List<OrderEntity> history = orderService.getAllOrders(BUYER);
        // 档案共三笔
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
        // 买家充 500000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("500000"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买家挂两笔买单
        OrderEntity o1 = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("1"), 1L);
        // 第二笔买单：1 BTC @ 40000
        OrderEntity o2 = orderService.createOrder(2L, 1002L, BUYER, Direction.BUY,
                new BigDecimal("40000"), new BigDecimal("1"), 2L);

        // 移除第一笔，两个索引同步清理
        orderService.removeOrder(o1);
        // 按订单 ID 查不到已移除的订单
        assertNull(orderService.getOrder(1001L));
        assertSame(o2, orderService.getOrder(1002L));
        // 按用户查只剩第二笔
        List<OrderEntity> remaining = orderService.getOrders(BUYER);
        // 剩余一笔
        assertEquals(1, remaining.size());
        assertSame(o2, remaining.get(0));

        // 重复移除同一份订单属于状态异常，应抛 IllegalStateException
        assertThrows(IllegalStateException.class, () -> orderService.removeOrder(o1));

        // 移除第二笔，活动名单清空
        orderService.removeOrder(o2);
        // 按订单 ID 查不到已移除的订单
        assertNull(orderService.getOrder(1002L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(assetService.checkTotalZero());
    }

    /** 全额撤买单：改状态、解冻全部冻结 USD、移出活动订单双索引。 */
    @Test
    void fullCancelFlowShouldUnfreezeAssetAndRemoveFromActiveOrders() {
        AssetService assetService = new AssetService();
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买家挂 1 BTC @ 61000，冻结 61000 美元
        OrderEntity order = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("1"), 1L);
        // 下单成功
        assertNotNull(order);
        assertAmount("61000", assetService.getAsset(BUYER, AssetType.USD).getFrozen());

        // 撤单三件套：改订单状态 + 解冻剩余冻结资金 + 从活动订单双索引移除
        // 注意：买单未成交量是 BTC 个数，解冻 USD 金额必须乘回价格（price × unfilledQuantity）
        order.cancel();
        // 按价格 × 未成交量解冻 61000 美元
        assertTrue(assetService.unfreeze(BUYER, AssetType.USD,
                order.getPrice().multiply(order.getUnfilledQuantity())));
        // 从活动订单双索引移除
        orderService.removeOrder(order);

        // 订单状态为 CANCELLED，资金全额退回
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
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));
        // 构造订单系统
        OrderService orderService = new OrderService(assetService);

        // 买家挂 61000 买 1 BTC（冻 61000 USD），卖家挂 1 BTC（冻 1 BTC）
        OrderEntity buyOrder = orderService.createOrder(1L, 1001L, BUYER, Direction.BUY,
                new BigDecimal("61000"), new BigDecimal("1"), 1L);
        // 卖家挂 1 BTC @ 61000 的卖单
        OrderEntity sellOrder = orderService.createOrder(2L, 2001L, SELLER, Direction.SELL,
                new BigDecimal("61000"), new BigDecimal("1"), 2L);
        // 买卖两笔订单都创建成功
        assertNotNull(buyOrder);
        assertNotNull(sellOrder);

        // 先成交 0.4 BTC：买家冻结栏出 24400 USD 给卖家可用，卖家冻结栏出 0.4 BTC 给买家可用
        buyOrder.fill(new BigDecimal("0.4"));
        // 卖单同步记 0.4 BTC 成交，剩 0.6 挂簿
        sellOrder.fill(new BigDecimal("0.4"));
        // 买家冻结 USD 划给卖家可用
        assertTrue(assetService.payFrozenToAvailable(BUYER, SELLER, AssetType.USD, new BigDecimal("24400")));
        assertTrue(assetService.payFrozenToAvailable(SELLER, BUYER, AssetType.BTC, new BigDecimal("0.4")));
        assertTrue(orderService.getOrders(BUYER).size() == 1);

        // 剩余 0.6 BTC 撤单：订单状态改取消，剩余冻结资金 61000 × 0.6 = 36600 USD 解冻，移出双索引
        buyOrder.cancel();
        // 解冻剩余 36600 美元
        assertTrue(assetService.unfreeze(BUYER, AssetType.USD,
                buyOrder.getPrice().multiply(buyOrder.getUnfilledQuantity())));
        // 撤单后移出活动订单双索引
        orderService.removeOrder(buyOrder);

        // 买单已取消、卖单仍部分成交挂簿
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
