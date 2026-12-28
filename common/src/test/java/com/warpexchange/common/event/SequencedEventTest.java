package com.warpexchange.common.event;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 定序事件单元测试：验证三种工厂方法填写的定序字段与业务字段。
 */
class SequencedEventTest {

    @Test
    void eventTypeShouldContainExactlyThreeStateChangingOperations() {
        EventType[] values = EventType.values();
        assertEquals(3, values.length);
        assertEquals(EventType.DEPOSIT, EventType.valueOf("DEPOSIT"));
        assertEquals(EventType.CREATE_ORDER, EventType.valueOf("CREATE_ORDER"));
        assertEquals(EventType.CANCEL_ORDER, EventType.valueOf("CANCEL_ORDER"));
    }

    @Test
    void depositFactoryShouldFillOnlyDepositFields() {
        SequencedEvent event = SequencedEvent.deposit(5, 4, 1700000000000L,
                2, AssetType.USD, new BigDecimal("61000"));

        assertEquals(5, event.sequenceId());
        assertEquals(4, event.previousId());
        assertEquals(1700000000000L, event.createdAt());
        assertEquals(EventType.DEPOSIT, event.type());
        assertEquals(2, event.userId());
        assertEquals(0, event.orderId());
        assertEquals(AssetType.USD, event.assetType());
        assertEquals(new BigDecimal("61000"), event.amount());
        assertNull(event.direction());
        assertNull(event.price());
        assertNull(event.quantity());
    }

    @Test
    void createOrderFactoryShouldUseSequenceIdAsOrderId() {
        SequencedEvent event = SequencedEvent.createOrder(7, 6, 1700000001000L,
                3, Direction.SELL, new BigDecimal("60000"), new BigDecimal("1.5"));

        assertEquals(7, event.sequenceId());
        assertEquals(6, event.previousId());
        assertEquals(1700000001000L, event.createdAt());
        assertEquals(EventType.CREATE_ORDER, event.type());
        assertEquals(3, event.userId());
        // 订单号即定序号，天然唯一
        assertEquals(event.sequenceId(), event.orderId());
        assertEquals(Direction.SELL, event.direction());
        assertEquals(new BigDecimal("60000"), event.price());
        assertEquals(new BigDecimal("1.5"), event.quantity());
        assertNull(event.assetType());
        assertNull(event.amount());
    }

    @Test
    void cancelOrderFactoryShouldCarryTargetOrderIdAndNoBusinessPayload() {
        SequencedEvent event = SequencedEvent.cancelOrder(9, 8, 1700000002000L, 2, 7);

        assertEquals(9, event.sequenceId());
        assertEquals(8, event.previousId());
        assertEquals(1700000002000L, event.createdAt());
        assertEquals(EventType.CANCEL_ORDER, event.type());
        assertEquals(2, event.userId());
        assertEquals(7, event.orderId());
        assertNull(event.direction());
        assertNull(event.price());
        assertNull(event.quantity());
        assertNull(event.assetType());
        assertNull(event.amount());
    }
}
