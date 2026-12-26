package com.warpexchange.common;

import java.math.BigDecimal;
import java.util.Objects;

public class OrderEntity {
    private final long orderId;
    private final long sequenceId;
    private final long userId;
    private final Direction direction;
    private final BigDecimal price;
    private final BigDecimal quantity;
    private final long createdAt;
    private BigDecimal unfilledQuantity;
    private OrderStatus status;

    public OrderEntity(long orderId, long sequenceId, long userId, Direction direction,
                       BigDecimal price, BigDecimal quantity, long createdAt) {
        this.orderId = orderId;
        this.sequenceId = sequenceId;
        this.userId = userId;
        this.direction = Objects.requireNonNull(direction);
        this.price = Objects.requireNonNull(price);
        this.quantity = Objects.requireNonNull(quantity);
        if (price.signum() <= 0 || quantity.signum() <= 0) {
            throw new IllegalArgumentException("price and quantity must be positive");
        }
        this.createdAt = createdAt;
        this.unfilledQuantity = quantity;
        this.status = OrderStatus.OPEN;
    }

    /** 成交一部分：扣减未成交量，并更新状态。 */
    public void fill(BigDecimal filledQuantity) {
        if (filledQuantity.signum() <= 0
                || filledQuantity.compareTo(unfilledQuantity) > 0) {
            throw new IllegalArgumentException("invalid filled quantity");
        }
        unfilledQuantity = unfilledQuantity.subtract(filledQuantity);
        status = unfilledQuantity.signum() == 0
                ? OrderStatus.FULLY_FILLED
                : OrderStatus.PARTIALLY_FILLED;
    }

    public void cancel() {
        if (status == OrderStatus.FULLY_FILLED) {
            throw new IllegalStateException("fully filled order cannot be cancelled");
        }
        status = OrderStatus.CANCELLED;
    }

    public long getOrderId() { return orderId; }
    public long getSequenceId() { return sequenceId; }
    public long getUserId() { return userId; }
    public Direction getDirection() { return direction; }
    public BigDecimal getPrice() { return price; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getUnfilledQuantity() { return unfilledQuantity; }
    public OrderStatus getStatus() { return status; }
    public long getCreatedAt() { return createdAt; }
}
