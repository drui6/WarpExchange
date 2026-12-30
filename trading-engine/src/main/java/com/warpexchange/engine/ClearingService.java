package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向、订单实体、订单状态
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;

// 金额类型
import java.math.BigDecimal;

/**
 * 清算系统：拿撮合结果真正划账，处理撤单解冻。
 *
 * <p>成交清算做三件事：
 * <ol>
 *   <li>买家冻结的 USD 转给卖家可用（成交价 × 成交量）；</li>
 *   <li>买家出价高于成交价时，多冻的差额解冻退回买家。
 *       例：买家出 61000，成交价 60000，退 1000；</li>
 *   <li>卖家冻结的 BTC 转给买家可用（成交量）。</li>
 * </ol>
 * 订单完全成交后移出活动名单，后续落库变历史订单。
 *
 * <p>划账失败说明账本和订单状态已经不一致，这是严重 bug，
 * 直接抛异常让问题暴露，不要悄悄吞掉继续跑。
 */
public class ClearingService {

    /** 资产系统：真正划账、解冻都走它。 */
    private final AssetService assetService;
    /** 订单系统：完全成交或撤单后把订单移出活动名单。 */
    private final OrderService orderService;
    /** 撮合引擎：撤单时把订单从订单簿摘下来。 */
    private final MatchingEngine matchingEngine;

    /**
     * 创建清算服务。
     *
     * @param assetService   资产系统
     * @param orderService   订单系统
     * @param matchingEngine 撮合引擎
     */
    public ClearingService(AssetService assetService, OrderService orderService,
                           MatchingEngine matchingEngine) {
        this.assetService = assetService;
        // 注入订单系统
        this.orderService = orderService;
        // 注入撮合引擎
        this.matchingEngine = matchingEngine;
    }

    /** 清算一笔撮合结果。 */
    public void settle(MatchResult result) {
        // 先分清谁是买单、谁是卖单，taker 和 maker 方向必然相反
        OrderEntity buyOrder = result.takerOrder().getDirection() == Direction.BUY
                ? result.takerOrder() : result.makerOrder();
        OrderEntity sellOrder = result.takerOrder().getDirection() == Direction.SELL
                ? result.takerOrder() : result.makerOrder();
        // 成交价取撮合结果里的 maker 价
        BigDecimal price = result.price();
        // 成交量取本次撮合数量
        BigDecimal quantity = result.quantity();

        // 1. 买家付钱：冻结 USD 转卖家可用
        mustSucceed(assetService.payFrozenToAvailable(
                buyOrder.getUserId(), sellOrder.getUserId(),
                AssetType.USD, price.multiply(quantity)), "pay USD");

        // 2. 差额退回：买家按自己出价冻结的，成交价更低就退差价部分
        BigDecimal refund = buyOrder.getPrice().subtract(price).multiply(quantity);
        // 有差价才退回，避免无意义的零金额转账
        if (refund.signum() > 0) {
            mustSucceed(assetService.unfreeze(
                    buyOrder.getUserId(), AssetType.USD, refund), "refund USD");
        }

        // 3. 卖家交币：冻结 BTC 转买家可用
        mustSucceed(assetService.payFrozenToAvailable(
                sellOrder.getUserId(), buyOrder.getUserId(),
                AssetType.BTC, quantity), "pay BTC");

        // 4. 完全成交的订单移出活动名单
        //    注意：一笔 taker 可能连续吃多个 maker，整个批次结束时 taker 已是 FULLY_FILLED，
        //    第一笔 settle 就会把它移出活动名单；后续几笔 settle 不能再重复移除，
        //    否则 OrderService.removeOrder 会因找不到订单而抛异常。已在活动名单里的才移除。
        if (buyOrder.getStatus() == OrderStatus.FULLY_FILLED
                && orderService.getOrder(buyOrder.getOrderId()) != null) {
            orderService.removeOrder(buyOrder);
        }
        // 卖家完全成交且仍在活动名单才移除，避免重复移除
        if (sellOrder.getStatus() == OrderStatus.FULLY_FILLED
                && orderService.getOrder(sellOrder.getOrderId()) != null) {
            orderService.removeOrder(sellOrder);
        }
    }

    /**
     * 撤单：摘订单簿、解冻剩余资产、改状态、移出活动名单。
     *
     * @return 被撤销的订单；订单不存在或已完全成交返回 null
     */
    public OrderEntity cancelOrder(long orderId) {
        OrderEntity order = orderService.getOrder(orderId);
        // 订单不存在或已完全成交，返回 null
        if (order == null) {
            return null;
        }
        // 先从订单簿摘下来，防止撤单瞬间被对手吃掉
        matchingEngine.removeFromBook(order);

        // 解冻剩余部分：买单退价格 × 未成交量 USD，卖单退未成交量 BTC
        boolean unfrozen = switch (order.getDirection()) {
            case BUY -> assetService.unfreeze(order.getUserId(), AssetType.USD,
                    order.getPrice().multiply(order.getUnfilledQuantity()));
            case SELL -> assetService.unfreeze(order.getUserId(), AssetType.BTC,
                    order.getUnfilledQuantity());
        };
        // 解冻必须成功，失败说明账本不一致
        mustSucceed(unfrozen, "unfreeze on cancel");

        // 订单标记为已撤销
        order.cancel();
        // 从活动名单移除，全量档案里仍保留
        orderService.removeOrder(order);
        // 返回被撤销的订单
        return order;
    }

    /** 划账必须成功，失败抛异常暴露账本不一致。 */
    private static void mustSucceed(boolean success, String action) {
        if (!success) {
            throw new IllegalStateException("clearing failed: " + action);
        }
    }
}
