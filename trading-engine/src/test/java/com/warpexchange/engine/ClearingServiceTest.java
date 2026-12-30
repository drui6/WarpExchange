package com.warpexchange.engine;

// 断言：相等 / 非空 / 为空 / 同一实例 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 公共模型：资产类型、买卖方向、订单实体与状态
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
// 金额类型与列表接口
import java.math.BigDecimal;
import java.util.List;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

/**
 * 清算系统集成测试：AssetService + OrderService + MatchingEngine + ClearingService 全链路验证。
 */
class ClearingServiceTest {

    /** 买家用户 ID。 */
    private static final long BUYER = 2L;
    /** 卖家用户 ID。 */
    private static final long SELLER = 3L;

    /** 资产系统。 */
    private AssetService assetService;
    /** 订单系统。 */
    private OrderService orderService;
    /** 撮合引擎。 */
    private MatchingEngine matchingEngine;
    /** 待测的清算服务。 */
    private ClearingService clearingService;

    /** 每个测试前重建四组件，保证用例之间互不影响。 */
    private void initServices() {
        assetService = new AssetService();
        // 基于同一资产系统构造订单系统
        orderService = new OrderService(assetService);
        // 新建撮合引擎
        matchingEngine = new MatchingEngine();
        // 组装清算服务
        clearingService = new ClearingService(assetService, orderService, matchingEngine);
    }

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

    /**
     * 下单并撮合，返回撮合结果列表（未清算）。
     *
     * @param sequenceId 定序号
     * @param orderId    订单 ID
     * @param userId     用户 ID
     * @param direction  买卖方向
     * @param price      价格字符串
     * @param quantity   数量字符串
     * @return 撮合结果列表
     */
    private List<MatchResult> placeAndMatch(long sequenceId, long orderId, long userId,
                                            Direction direction, String price, String quantity) {
        OrderEntity order = orderService.createOrder(sequenceId, orderId, userId, direction,
                new BigDecimal(price), new BigDecimal(quantity), sequenceId * 1000L);
        // 下单必须成功，否则后续断言无意义
        assertNotNull(order, "createOrder should succeed");
        // 返回撮合结果列表
        return matchingEngine.processOrder(order);
    }

    /** 全额成交：买家付钱退差价得币、卖家得钱，双方移出活动名单和盘口。 */
    @Test
    void fullMatchShouldPaySellerRefundPriceDifferenceAndRemoveBothOrders() {
        initServices();
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));

        // 卖家挂 1 BTC @ 60000，买家出 61000 吃单
        assertTrue(placeAndMatch(1L, 101L, SELLER, Direction.SELL, "60000", "1").isEmpty());
        // 买家出 61000 吃单，产生一笔成交
        List<MatchResult> matches = placeAndMatch(2L, 102L, BUYER, Direction.BUY, "61000", "1");

        // 按 Maker 价 60000 成交 1 BTC
        assertEquals(1, matches.size());
        // 取成交结果核对价格与数量
        MatchResult match = matches.get(0);
        // 成交价取卖家挂单价
        assertAmount("60000", match.price());
        assertAmount("1", match.quantity());

        // 执行清算划转
        clearingService.settle(match);

        // 买家：按 61000 冻结，实付 60000，退回差价 1000；拿到 1 BTC
        assertAmount("1000", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("1", assetService.getAsset(BUYER, AssetType.BTC).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.BTC).getFrozen());

        // 卖家：收到 60000 USD，1 BTC 已交付
        assertAmount("60000", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());

        // 双方完全成交，移出活动名单和订单簿
        assertNull(orderService.getOrder(101L));
        assertNull(orderService.getOrder(102L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(orderService.getOrders(SELLER).isEmpty());
        assertTrue(matchingEngine.getBuyBook().isEmpty());
        assertTrue(matchingEngine.getSellBook().isEmpty());
        assertTrue(assetService.checkTotalZero());
    }

    /** 部分成交：已成交部分退差价，买单剩余部分继续挂簿并保持 PARTIALLY_FILLED。 */
    @Test
    void partialFillShouldRefundDifferenceOnFilledPartAndKeepBuyOrderActive() {
        initServices();
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 卖家充 0.4 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("0.4"));

        // 卖家挂 0.4 BTC @ 60000；买家挂 1 BTC @ 61000，只吃到 0.4
        placeAndMatch(1L, 201L, SELLER, Direction.SELL, "60000", "0.4");
        // 买家出 61000 买 1 BTC，只吃到 0.4
        List<MatchResult> matches = placeAndMatch(2L, 202L, BUYER, Direction.BUY, "61000", "1");

        // 成交一笔，按 Maker 价 60000 成交 0.4 BTC
        assertEquals(1, matches.size());
        assertAmount("60000", matches.get(0).price());
        assertAmount("0.4", matches.get(0).quantity());

        // 执行清算划转
        clearingService.settle(matches.get(0));

        // 买家：实付 24000，差价 (61000-60000)*0.4 = 400 退回可用；剩余冻结 61000*0.6 = 36600
        assertAmount("400", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("36600", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("0.4", assetService.getAsset(BUYER, AssetType.BTC).getAvailable());

        // 卖家：收 24000 USD，0.4 BTC 已全部交付
        assertAmount("24000", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());

        // 卖单完全成交被移除；买单部分成交仍在活动名单，剩余 0.6 挂在买盘
        assertNull(orderService.getOrder(201L));
        // 取剩余买单核对状态与未成交量
        OrderEntity restingBuy = orderService.getOrder(202L);
        // 买单仍在活动名单
        assertNotNull(restingBuy);
        assertEquals(OrderStatus.PARTIALLY_FILLED, restingBuy.getStatus());
        assertAmount("0.6", restingBuy.getUnfilledQuantity());
        assertEquals(1, orderService.getOrders(BUYER).size());
        assertTrue(orderService.getOrders(SELLER).isEmpty());
        assertEquals(1, matchingEngine.getBuyBook().size());
        assertSame(restingBuy, matchingEngine.getBuyBook().get(0));
        assertTrue(matchingEngine.getSellBook().isEmpty());
        assertTrue(assetService.checkTotalZero());
    }

    /** 卖单做 Taker 吃买单 Maker：按 Maker 价成交，清算时买卖角色不能搞反。 */
    @Test
    void sellTakerMatchingBuyMakerShouldSettleWithCorrectRoles() {
        initServices();
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));

        // 买家先挂 0.5 BTC @ 61000（maker），卖家出 0.5 BTC @ 60000（taker）吃单
        assertTrue(placeAndMatch(1L, 301L, BUYER, Direction.BUY, "61000", "0.5").isEmpty());
        // 卖家出 0.5 BTC 吃买单，产生一笔成交
        List<MatchResult> matches = placeAndMatch(2L, 302L, SELLER, Direction.SELL, "60000", "0.5");

        // 成交一笔，核对成交价与数量
        assertEquals(1, matches.size());
        // 按 maker 价成交：61000
        assertAmount("61000", matches.get(0).price());
        assertAmount("0.5", matches.get(0).quantity());

        // 执行清算划转
        clearingService.settle(matches.get(0));

        // 买家：冻结 61000*0.5 = 30500 全部付清，无差价可退；剩下 30500 可用，收到 0.5 BTC
        assertAmount("30500", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("0.5", assetService.getAsset(BUYER, AssetType.BTC).getAvailable());
        // 卖家：收到 30500 USD，卖出 0.5 BTC 后剩 0.5 BTC 可用
        assertAmount("30500", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0.5", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());

        // 双方完全成交均被移出
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(orderService.getOrders(SELLER).isEmpty());
        assertTrue(matchingEngine.getBuyBook().isEmpty());
        assertTrue(assetService.checkTotalZero());
    }

    /** 一单吃多档：逐笔清算全部成功，只有完全成交的订单被移除，部分成交的留在盘口。 */
    @Test
    void takerEatingMultipleMakersShouldSettleEachMatchAndOnlyRemoveFullyFilled() {
        initServices();
        // 三个卖家分别挂不同价位的卖单
        long seller1 = 11L;
        // 第二个卖家 ID
        long seller2 = 12L;
        // 第三个卖家 ID
        long seller3 = 13L;
        // 买家充 70000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("70000"));
        // 卖家 1 充 0.3 个 BTC
        assetService.deposit(seller1, AssetType.BTC, new BigDecimal("0.3"));
        // 卖家 2 充 0.3 个 BTC
        assetService.deposit(seller2, AssetType.BTC, new BigDecimal("0.3"));
        // 卖家 3 充 0.5 个 BTC
        assetService.deposit(seller3, AssetType.BTC, new BigDecimal("0.5"));

        // 卖家 1 挂 0.3 BTC @ 60000
        placeAndMatch(1L, 401L, seller1, Direction.SELL, "60000", "0.3");
        // 卖家 2 挂 0.3 BTC @ 60100
        placeAndMatch(2L, 402L, seller2, Direction.SELL, "60100", "0.3");
        // 卖家 3 挂 0.5 BTC @ 60200
        placeAndMatch(3L, 403L, seller3, Direction.SELL, "60200", "0.5");

        // 买家出 60200 买 0.8：吃光 s1(0.3@60000)、s2(0.3@60100)，再吃 s3 0.2@60200（剩 0.3）
        List<MatchResult> matches = placeAndMatch(10L, 404L, BUYER, Direction.BUY, "60200", "0.8");
        // 一笔买单吃掉三个卖单，产生三笔成交
        assertEquals(3, matches.size());
        // 逐笔清算
        for (MatchResult match : matches) {
            clearingService.settle(match);
        }

        // 买家：总冻结 60200*0.8 = 48160；实付 18000+18030+12040 = 48070；退差价 60+30 = 90
        // 可用 = 70000 - 48160 + 90 = 21930；冻结 = 0；拿到 0.8 BTC
        assertAmount("21930", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertAmount("0.8", assetService.getAsset(BUYER, AssetType.BTC).getAvailable());

        assertAmount("18000", assetService.getAsset(seller1, AssetType.USD).getAvailable());
        assertAmount("18030", assetService.getAsset(seller2, AssetType.USD).getAvailable());
        assertAmount("12040", assetService.getAsset(seller3, AssetType.USD).getAvailable());
        // s3 还剩 0.3 BTC 冻结（对应未成交的 0.3 卖单）
        assertAmount("0.3", assetService.getAsset(seller3, AssetType.BTC).getFrozen());
        assertAmount("0", assetService.getAsset(seller3, AssetType.BTC).getAvailable());

        // 买家、s1、s2 完全成交移除；s3 部分成交仍留在活动名单和卖盘
        assertNull(orderService.getOrder(404L));
        assertNull(orderService.getOrder(401L));
        assertNull(orderService.getOrder(402L));
        // 取部分成交的卖单核对状态与未成交量
        OrderEntity restingSell = orderService.getOrder(403L);
        // 卖单仍在活动名单
        assertNotNull(restingSell);
        assertEquals(OrderStatus.PARTIALLY_FILLED, restingSell.getStatus());
        assertAmount("0.3", restingSell.getUnfilledQuantity());
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(orderService.getOrders(seller1).isEmpty());
        assertTrue(orderService.getOrders(seller2).isEmpty());
        assertEquals(1, orderService.getOrders(seller3).size());

        assertEquals(1, matchingEngine.getSellBook().size());
        assertSame(restingSell, matchingEngine.getSellBook().get(0));
        assertTrue(matchingEngine.getBuyBook().isEmpty());
        assertTrue(assetService.checkTotalZero());
    }

    /** 撤单：摘单簿、解冻剩余资产、状态置为 CANCELLED 并移出活动名单；重复撤单返回 null。 */
    @Test
    void cancelOrderShouldUnfreezeAndRemoveRestingBuyAndSellOrders() {
        initServices();
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 卖家充 1 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("1"));

        // 买家挂 1 BTC @ 61000
        placeAndMatch(1L, 501L, BUYER, Direction.BUY, "61000", "1");
        // 卖家挂 1 BTC @ 65000，双方不交叉
        placeAndMatch(2L, 502L, SELLER, Direction.SELL, "65000", "1");
        // 买盘与卖盘各有一笔挂单
        assertEquals(1, matchingEngine.getBuyBook().size());
        assertEquals(1, matchingEngine.getSellBook().size());

        // 撤买单：退 61000 USD，摘单簿，状态取消，移出活动名单
        OrderEntity cancelledBuy = clearingService.cancelOrder(501L);
        // 撤单返回被撤销的订单
        assertNotNull(cancelledBuy);
        assertEquals(OrderStatus.CANCELLED, cancelledBuy.getStatus());
        assertAmount("61000", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertNull(orderService.getOrder(501L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(matchingEngine.getBuyBook().isEmpty());

        // 撤卖单：退 1 BTC
        OrderEntity cancelledSell = clearingService.cancelOrder(502L);
        // 撤单返回被撤销的订单
        assertNotNull(cancelledSell);
        assertEquals(OrderStatus.CANCELLED, cancelledSell.getStatus());
        assertAmount("1", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getFrozen());
        assertNull(orderService.getOrder(502L));
        assertTrue(orderService.getOrders(SELLER).isEmpty());
        assertTrue(matchingEngine.getSellBook().isEmpty());

        // 不存在的订单/重复撤单返回 null
        assertNull(clearingService.cancelOrder(501L));
        assertNull(clearingService.cancelOrder(999999L));
        assertTrue(assetService.checkTotalZero());
    }

    /** 部分成交后撤单：只解冻未成交部分对应的资产，已成交部分不受影响。 */
    @Test
    void cancelPartiallyFilledOrderShouldOnlyUnfreezeRemainingAmount() {
        initServices();
        // 买家充 61000 美元
        assetService.deposit(BUYER, AssetType.USD, new BigDecimal("61000"));
        // 卖家充 0.4 个 BTC
        assetService.deposit(SELLER, AssetType.BTC, new BigDecimal("0.4"));

        // 买家挂 1 BTC @ 61000；卖家 0.4 BTC @ 61000 吃掉 0.4，买家剩 0.6 挂簿
        placeAndMatch(1L, 601L, BUYER, Direction.BUY, "61000", "1");
        // 卖家出 0.4 BTC 吃单，产生一笔成交
        List<MatchResult> matches = placeAndMatch(2L, 602L, SELLER, Direction.SELL, "61000", "0.4");
        // 成交一笔并清算
        assertEquals(1, matches.size());
        // 执行清算划转
        clearingService.settle(matches.get(0));

        // 清算后：买家已付 24400，冻结 36600；卖家已收 24400，买家有 0.4 BTC
        assertAmount("24400", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0.4", assetService.getAsset(BUYER, AssetType.BTC).getAvailable());
        assertAmount("36600", assetService.getAsset(BUYER, AssetType.USD).getFrozen());

        // 撤销剩余买单：只退剩余 0.6 对应的 36600 USD
        OrderEntity cancelled = clearingService.cancelOrder(601L);
        // 撤单返回被撤销的订单
        assertNotNull(cancelled);
        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertAmount("36600", assetService.getAsset(BUYER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(BUYER, AssetType.USD).getFrozen());
        assertNull(orderService.getOrder(601L));
        assertTrue(orderService.getOrders(BUYER).isEmpty());
        assertTrue(matchingEngine.getBuyBook().isEmpty());

        // 卖家已成交部分不受撤单影响
        assertAmount("24400", assetService.getAsset(SELLER, AssetType.USD).getAvailable());
        assertAmount("0", assetService.getAsset(SELLER, AssetType.BTC).getAvailable());
        assertTrue(assetService.checkTotalZero());
    }

    /** 账本与订单状态不一致导致划账失败时，抛异常暴露问题而不是悄悄吞掉。 */
    @Test
    void settleShouldThrowIllegalStateExceptionWhenLedgerInconsistent() {
        initServices();
        // 绕过资产冻结，直接构造两笔订单和撮合结果，买家冻结栏是 0，付款必然失败
        OrderEntity buyOrder = new OrderEntity(1L, 1L, BUYER, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"), 0L);
        // 构造卖单
        OrderEntity sellOrder = new OrderEntity(2L, 2L, SELLER, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1"), 0L);
        // 构造买卖双方账本不一致的成交结果
        MatchResult inconsistent = new MatchResult(buyOrder, sellOrder,
                new BigDecimal("60000"), new BigDecimal("1"));

        // 清算失败应抛 IllegalStateException
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> clearingService.settle(inconsistent));
        // 异常信息指出 USD 付款失败
        assertTrue(ex.getMessage().contains("pay USD"),
                () -> "unexpected message: " + ex.getMessage());
        assertTrue(assetService.checkTotalZero());
    }
}
