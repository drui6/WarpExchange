package com.warpexchange.common;

// 金额类型：钱不能用 double，必须用 BigDecimal
import java.math.BigDecimal;
// 空值检查工具：构造时快速失败
import java.util.Objects;

/**
 * 订单实体：表示用户下的一笔限价单。
 *
 * <p>一笔订单从创建到结束会经历：挂单等待（OPEN）→ 部分成交
 * （PARTIALLY_FILLED）→ 全部成交（FULLY_FILLED），或者中途被撤销
 * （CANCELLED）。
 *
 * <p>设计原则：订单的价格、数量等基本信息一旦创建就不能修改，
 * 只有"未成交数量"和"状态"会随着成交/撤销而变化。这样交易引擎
 * 每次处理同一个订单序列，得到的结果永远一致（确定性状态机）。
 */
public class OrderEntity {

    /** 订单 ID：用户看到的订单编号，全系统唯一。 */
    private final long orderId;

    /**
     * 定序号：定序系统给每个请求排的队号，全局递增。
     * 撮合时同价订单按定序号排队，先到先成交，靠的就是它。
     */
    private final long sequenceId;

    /** 下单用户的 ID。 */
    private final long userId;

    /** 买卖方向：BUY 买入 / SELL 卖出。 */
    private final Direction direction;

    /**
     * 限价价格：买单表示最高愿意出多少钱，卖单表示最低愿意卖多少钱。
     * 用 BigDecimal 不用 double，因为钱不能有浮点误差。
     */
    private final BigDecimal price;

    /** 下单总数量（BTC 的个数），创建后不变。 */
    private final BigDecimal quantity;

    /** 创建时间（毫秒时间戳），由外部传入，保证重放时结果一致。 */
    private final long createdAt;

    /**
     * 未成交数量：刚创建时等于总数量，每成交一部分就扣减一部分，
     * 扣到 0 说明全部成交。这是订单上少数能变的字段之一。
     */
    private BigDecimal unfilledQuantity;

    /** 订单状态：OPEN / PARTIALLY_FILLED / FULLY_FILLED / CANCELLED。 */
    private OrderStatus status;

    /**
     * 创建一笔新订单。
     *
     * @param orderId    订单 ID
     * @param sequenceId 定序号
     * @param userId     下单用户 ID
     * @param direction  买卖方向，不能为 null
     * @param price      限价价格，必须大于 0
     * @param quantity   下单数量，必须大于 0
     * @param createdAt  创建时间（毫秒时间戳）
     */
    public OrderEntity(long orderId, long sequenceId, long userId, Direction direction,
                       BigDecimal price, BigDecimal quantity, long createdAt) {
        this.orderId = orderId;
        // 记录定序号，撮合时同价订单按它排队
        this.sequenceId = sequenceId;
        // 记录下单用户 ID
        this.userId = userId;
        // requireNonNull：传 null 立刻抛异常，快速失败，不让错误数据进系统
        this.direction = Objects.requireNonNull(direction);
        // 价格不能为 null，传空立即失败
        this.price = Objects.requireNonNull(price);
        // 数量不能为 null，传空立即失败
        this.quantity = Objects.requireNonNull(quantity);
        // signum() 返回 -1/0/1，表示负数/零/正数；价格和数量必须为正
        if (price.signum() <= 0 || quantity.signum() <= 0) {
            throw new IllegalArgumentException("price and quantity must be positive");
        }
        // 记录创建时间，重放时保证一致
        this.createdAt = createdAt;
        // 新订单还没成交，未成交量就是总数量
        this.unfilledQuantity = quantity;
        // 新订单初始状态为挂单等待
        this.status = OrderStatus.OPEN;
    }

    /**
     * 成交一部分时调用：扣减未成交量，并更新状态。
     *
     * <p>例如买 1 个 BTC，先成交 0.3，未成交量剩 0.7，
     * 状态变为 PARTIALLY_FILLED；再成交 0.7，未成交量归零，
     * 状态变为 FULLY_FILLED。
     *
     * @param filledQuantity 本次成交数量，必须大于 0 且不超过未成交量
     */
    public void fill(BigDecimal filledQuantity) {
        if (filledQuantity.signum() <= 0
                || filledQuantity.compareTo(unfilledQuantity) > 0) {
            throw new IllegalArgumentException("invalid filled quantity");
        }
        // 扣减未成交量
        unfilledQuantity = unfilledQuantity.subtract(filledQuantity);
        // 未成交量归零为全部成交，否则为部分成交
        status = unfilledQuantity.signum() == 0
                ? OrderStatus.FULLY_FILLED
                : OrderStatus.PARTIALLY_FILLED;
    }

    /**
     * 撤销订单。已经全部成交的订单不能撤销，直接抛异常。
     * 注意：这里只改状态，解冻资产是清算系统的事，不在这里做。
     */
    public void cancel() {
        if (status == OrderStatus.FULLY_FILLED) {
            throw new IllegalStateException("fully filled order cannot be cancelled");
        }
        // 标记订单为已撤销
        status = OrderStatus.CANCELLED;
    }

    // 以下都是只读的 getter。没有 setter：
    // 状态只能通过 fill() 和 cancel() 改变，外人不能乱改。

    /** 订单 ID。 */
    public long getOrderId() { return orderId; }

    /** 定序号，同价订单按它排队。 */
    public long getSequenceId() { return sequenceId; }

    /** 下单用户 ID。 */
    public long getUserId() { return userId; }

    /** 买卖方向。 */
    public Direction getDirection() { return direction; }

    /** 限价价格。 */
    public BigDecimal getPrice() { return price; }

    /** 下单总数量。 */
    public BigDecimal getQuantity() { return quantity; }

    /** 剩余未成交数量。 */
    public BigDecimal getUnfilledQuantity() { return unfilledQuantity; }

    /** 当前订单状态。 */
    public OrderStatus getStatus() { return status; }

    /** 创建时间（毫秒时间戳）。 */
    public long getCreatedAt() { return createdAt; }
}