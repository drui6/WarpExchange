package com.warpexchange.common.event;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;

// 金额类型
import java.math.BigDecimal;

/**
 * 定序事件：定序器给每个请求发的“排队号牌”。
 *
 * <p>字段分两组：
 * <ul>
 *   <li>定序信息：sequenceId 是全局递增序号，previousId 指向上一个事件，
 *       像链条一样串起来。引擎靠它去重（序号已处理过就丢弃）
 *       和查漏（previousId 对不上说明中间丢了事件，要去数据库补）；</li>
 *   <li>业务信息：按事件类型取用，无关字段为 null。
 *       下单用 direction/price/quantity，撤单用 orderId，
 *       充值用 assetType/amount。</li>
 * </ul>
 *
 * <p>用扁平结构而不是每个类型一个子类，是为了以后转 JSON 进 Kafka 简单，
 * 一份格式通吃。createdAt 由定序器打时间戳，引擎重放时用事件里的时间，
 * 不用当前时间，保证重放结果和当初一致。
 *
 * @param sequenceId 全局递增定序号
 * @param previousId 上一个事件的定序号，用于查漏
 * @param createdAt  事件时间戳（毫秒），由定序器写入，仅用于展示和 K 线分桶
 * @param type       事件类型
 * @param userId     事件所属用户 ID
 * @param orderId    订单 ID：下单事件等于定序号，撤单事件是要撤的订单号，充值事件为 0
 * @param direction  买卖方向，仅下单事件有值
 * @param price      限价价格，仅下单事件有值
 * @param quantity   下单数量，仅下单事件有值
 * @param assetType  资产类型，仅充值事件有值
 * @param amount     充值金额，仅充值事件有值
 */
public record SequencedEvent(
        long sequenceId,
        long previousId,
        long createdAt,
        EventType type,
        long userId,
        long orderId,
        Direction direction,
        BigDecimal price,
        BigDecimal quantity,
        AssetType assetType,
        BigDecimal amount) {

    /** 构造充值事件。 */
    public static SequencedEvent deposit(long sequenceId, long previousId, long createdAt,
                                         long userId, AssetType assetType, BigDecimal amount) {
        return new SequencedEvent(sequenceId, previousId, createdAt, EventType.DEPOSIT,
                userId, 0, null, null, null, assetType, amount);
    }

    /** 构造下单事件。orderId 与 sequenceId 相同，订单号即定序号，天然唯一。 */
    public static SequencedEvent createOrder(long sequenceId, long previousId, long createdAt,
                                             long userId, Direction direction,
                                             BigDecimal price, BigDecimal quantity) {
        return new SequencedEvent(sequenceId, previousId, createdAt, EventType.CREATE_ORDER,
                userId, sequenceId, direction, price, quantity, null, null);
    }

    /** 构造撤单事件。orderId 是要撤的那笔订单号。 */
    public static SequencedEvent cancelOrder(long sequenceId, long previousId, long createdAt,
                                             long userId, long orderId) {
        return new SequencedEvent(sequenceId, previousId, createdAt, EventType.CANCEL_ORDER,
                userId, orderId, null, null, null, null, null);
    }
}
