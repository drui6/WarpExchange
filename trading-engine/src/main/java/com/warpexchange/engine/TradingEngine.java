package com.warpexchange.engine;

// 公共模型：资产实体、资产类型、买卖方向、订单实体
import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
// 定序事件格式：事件处理入口的入参
import com.warpexchange.common.event.SequencedEvent;

// 金额类型
import java.math.BigDecimal;
// 列表接口
import java.util.List;
// Map 接口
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

    /** 资产系统：账本，充值、冻结、划账都走它。 */
    private final AssetService assetService = new AssetService();
    /** 订单系统：管理活动订单双索引。 */
    private final OrderService orderService = new OrderService(assetService);
    /** 撮合引擎：维护买卖订单簿并撮合。 */
    private final MatchingEngine matchingEngine = new MatchingEngine();
    /** 清算系统：按撮合结果划账、处理撤单解冻。 */
    private final ClearingService clearingService =
            new ClearingService(assetService, orderService, matchingEngine);

    /** 已处理的最大事件序号，0 表示还没处理过。去重和查漏都靠它。 */
    private long lastProcessedSequenceId;

    /**
     * 下单结果：订单为 null 表示余额不足下单失败；matches 是本次撮合成交列表。
     *
     * @param order   创建的订单，失败为 null
     * @param matches 本次撮合产生的成交列表，无成交为空列表
     */
    public record CreateOrderResult(OrderEntity order, List<MatchResult> matches) {
        /** 下单是否成功（订单不为 null）。 */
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
        // 返回订单与本次成交列表
        return new CreateOrderResult(order, matches);
    }

    /**
     * 撤单。校验订单属于该用户，防止撤别人的单。
     *
     * @return 被撤销的订单；不存在、已成交或不是本人的返回 null
     */
    public synchronized OrderEntity cancelOrder(long userId, long orderId) {
        OrderEntity order = orderService.getOrder(orderId);
        // 订单不存在或不属于当前用户，拒绝撤单
        if (order == null || order.getUserId() != userId) {
            return null;
        }
        // 交给清算系统摘簿、解冻、改状态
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

    /** 查用户全部订单（含已成交、已撤销），按创建时间倒序。 */
    public List<OrderEntity> getAllOrders(long userId) {
        return orderService.getAllOrders(userId);
    }

    /** 买盘盘口（排队顺序）。 */
    public List<OrderEntity> getBuyBook() {
        return matchingEngine.getBuyBook();
    }

    /** 卖盘盘口（排队顺序）。 */
    public List<OrderEntity> getSellBook() {
        return matchingEngine.getSellBook();
    }

    /** 事件处理结果状态。 */
    public enum ProcessStatus {
        /** 正常处理完成。 */
        PROCESSED,
        /** 重复事件，已处理过，直接丢弃。 */
        DUPLICATE,
        /** 发现丢事件，previousId 对不上，暂停处理等补齐。 */
        GAP
    }

    /**
     * 事件处理结果。
     *
     * @param status      处理状态
     * @param orderResult 下单事件的结果，其他事件为 null
     * @param matches     本次撮合成交列表，无成交为空列表
     */
    public record ProcessResult(ProcessStatus status, CreateOrderResult orderResult,
                                List<MatchResult> matches) {
    }

    /**
     * 处理一个定序事件：先去重查漏，再按类型分发。
     *
     * <p>消息中间件是至少一次投递，重复和丢失都可能发生：
     * <ul>
     *   <li>sequenceId 小于等于已处理最大值 → 重复，丢弃。
     *       充值重复处理会多给钱，去重是保命的；</li>
     *   <li>previousId 不等于已处理最大值 → 中间丢了事件，
     *       返回 GAP 不处理，调用方去数据库补齐缺失事件后重试。</li>
     * </ul>
     * 两道检查都过，才真正改变引擎状态，最后推进已处理序号。
     */
    public synchronized ProcessResult processEvent(SequencedEvent event) {
        if (event.sequenceId() <= lastProcessedSequenceId) {
            return new ProcessResult(ProcessStatus.DUPLICATE, null, List.of());
        }
        // previousId 对不上说明中间丢事件，返回 GAP 不处理
        if (event.previousId() != lastProcessedSequenceId) {
            return new ProcessResult(ProcessStatus.GAP, null, List.of());
        }
        // 按事件类型分发到对应业务
        ProcessResult result = switch (event.type()) {
            case DEPOSIT -> {
                deposit(event.userId(), event.assetType(), event.amount());
                // 充值处理完成，无订单结果与成交
                yield new ProcessResult(ProcessStatus.PROCESSED, null, List.of());
            }
            case CREATE_ORDER -> {
                CreateOrderResult orderResult = createOrder(
                        event.sequenceId(), event.orderId(), event.userId(),
                        event.direction(), event.price(), event.quantity(),
                        event.createdAt());
                // 下单处理完成，带回订单结果与成交列表
                yield new ProcessResult(ProcessStatus.PROCESSED, orderResult,
                        orderResult.matches());
            }
            case CANCEL_ORDER -> {
                cancelOrder(event.userId(), event.orderId());
                // 撤单处理完成，无订单结果与成交
                yield new ProcessResult(ProcessStatus.PROCESSED, null, List.of());
            }
        };
        // 处理成功才推进序号，失败抛异常时序号不动，事件可以重试
        lastProcessedSequenceId = event.sequenceId();
        // 返回处理结果
        return result;
    }

    /** 已处理的最大事件序号，供监控和恢复核对。 */
    public synchronized long getLastProcessedSequenceId() {
        return lastProcessedSequenceId;
    }

    /** 对账：每种资产全系统总和为零返回 true。 */
    public boolean checkTotalZero() {
        return assetService.checkTotalZero();
    }
}
