package com.warpexchange.engine;

import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 交易引擎：资产、订单、撮合、清算四组件的门面。
 *
 * <p>引擎是确定性状态机：同样的事件序列进来，结果永远一样。
 * 所有写操作 synchronized 串行执行，保证单线程处理事件的语义，
 * 以后从 Kafka 消费事件时也保持一个事件处理完再处理下一个。
 *
 * <p>外部只通过本类操作引擎，不直接碰内部四组件，
 * 这样内部实现以后怎么改，外面都不受影响。
 */
public class TradingEngine {

    private final AssetService assetService = new AssetService();
    private final OrderService orderService = new OrderService(assetService);
    private final MatchingEngine matchingEngine = new MatchingEngine();
    private final ClearingService clearingService =
            new ClearingService(assetService, orderService, matchingEngine);

    /** 下单结果：订单为 null 表示余额不足下单失败；matches 是本次撮合成交列表。 */
    public record CreateOrderResult(OrderEntity order, List<MatchResult> matches) {
        public boolean success() {
            return order != null;
        }
    }

    /** 充值（模拟外部转账到账）。 */
    public synchronized boolean deposit(long userId, AssetType type, BigDecimal amount) {
        return assetService.deposit(userId, type, amount);
    }

    /**
     * 下单全流程：建单冻结 → 撮合 → 逐笔清算。
     *
     * @param sequenceId 定序系统发的序号，保证全系统顺序一致
     * @param createdAt  事件时间戳，由外部传入保证重放确定性
     */
    public synchronized CreateOrderResult createOrder(long sequenceId, long orderId,
                                                      long userId, Direction direction,
                                                      BigDecimal price, BigDecimal quantity,
                                                      long createdAt) {
        // 第一步：建单并冻结资产，余额不足直接失败
        OrderEntity order = orderService.createOrder(
                sequenceId, orderId, userId, direction, price, quantity, createdAt);
        if (order == null) {
            return new CreateOrderResult(null, List.of());
        }
        // 第二步：撮合，得到成交列表（可能为空，订单挂簿排队）
        List<MatchResult> matches = matchingEngine.processOrder(order);
        // 第三步：逐笔清算划账
        for (MatchResult match : matches) {
            clearingService.settle(match);
        }
        return new CreateOrderResult(order, matches);
    }

    /**
     * 撤单。校验订单属于该用户，防止撤别人的单。
     *
     * @return 被撤销的订单；不存在、已成交或不是本人的返回 null
     */
    public synchronized OrderEntity cancelOrder(long userId, long orderId) {
        OrderEntity order = orderService.getOrder(orderId);
        if (order == null || order.getUserId() != userId) {
            return null;
        }
        return clearingService.cancelOrder(orderId);
    }

    /** 查用户资产（USD、BTC 两份）。 */
    public Map<AssetType, AssetEntity> getAssets(long userId) {
        return assetService.getAssets(userId);
    }

    /** 查用户活动订单。 */
    public List<OrderEntity> getOrders(long userId) {
        return orderService.getOrders(userId);
    }

    /** 买盘盘口（排队顺序）。 */
    public List<OrderEntity> getBuyBook() {
        return matchingEngine.getBuyBook();
    }

    /** 卖盘盘口（排队顺序）。 */
    public List<OrderEntity> getSellBook() {
        return matchingEngine.getSellBook();
    }

    /** 对账：每种资产全系统总和为零返回 true。 */
    public boolean checkTotalZero() {
        return assetService.checkTotalZero();
    }
}
