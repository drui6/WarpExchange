package com.warpexchange.common.event;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为空
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 定序事件单元测试：验证三种工厂方法填写的定序字段与业务字段。
 */
class SequencedEventTest {

    /** 事件类型枚举恰好包含三种能改变引擎状态的操作。 */
    @Test
    void eventTypeShouldContainExactlyThreeStateChangingOperations() {
        // 枚举值恰好三种
        EventType[] values = EventType.values();
        // 断言三种事件类型可按名称解析
        assertEquals(3, values.length);
        assertEquals(EventType.DEPOSIT, EventType.valueOf("DEPOSIT"));
        assertEquals(EventType.CREATE_ORDER, EventType.valueOf("CREATE_ORDER"));
        assertEquals(EventType.CANCEL_ORDER, EventType.valueOf("CANCEL_ORDER"));
    }

    /** 充值工厂：只填 userId、assetType、amount，orderId 为 0，其余业务字段为 null。 */
    @Test
    void depositFactoryShouldFillOnlyDepositFields() {
        // 构造充值事件
        SequencedEvent event = SequencedEvent.deposit(5, 4, 1700000000000L,
                2, AssetType.USD, new BigDecimal("61000"));

        // 断言定序字段与充值字段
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

    /** 下单工厂：订单号等于定序号，填 direction/price/quantity，充值字段为 null。 */
    @Test
    void createOrderFactoryShouldUseSequenceIdAsOrderId() {
        // 构造下单事件
        SequencedEvent event = SequencedEvent.createOrder(7, 6, 1700000001000L,
                3, Direction.SELL, new BigDecimal("60000"), new BigDecimal("1.5"));

        // 断言定序字段与下单字段，订单号等于定序号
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

    /** 撤单工厂：只带 userId 和目标 orderId，其余业务字段全为 null。 */
    @Test
    void cancelOrderFactoryShouldCarryTargetOrderIdAndNoBusinessPayload() {
        // 构造撤单事件
        SequencedEvent event = SequencedEvent.cancelOrder(9, 8, 1700000002000L, 2, 7);

        // 断言定序字段与撤单目标订单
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
