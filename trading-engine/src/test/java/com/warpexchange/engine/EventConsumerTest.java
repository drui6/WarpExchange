package com.warpexchange.engine;

// JSON 序列化：把定序事件转成 Kafka 消息体
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring Kafka 手动确认接口
import org.springframework.kafka.support.Acknowledgment;
// JdbcTemplate 与 H2 数据源：构造空事件表的 EngineState
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// 金额类型
import java.math.BigDecimal;
import java.util.UUID;

// 断言：相等 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：验证 ack 调用次数
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 事件消费者测试：验证 JSON 反序列化、手动 ack、重复事件照常确认与 GAP 不确认。
 */
class EventConsumerTest {

    /** JSON 序列化工具，与生产端同一份事件格式。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 构造一个空事件表的引擎状态，模拟刚启动的独立引擎进程。 */
    private static EngineState newEngineState() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:consumer_test_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS sequenced_events (
                    sequence_id BIGINT NOT NULL,
                    previous_id BIGINT NOT NULL,
                    created_at BIGINT NOT NULL,
                    type VARCHAR(32) NOT NULL,
                    user_id BIGINT NOT NULL,
                    order_id BIGINT NULL,
                    direction VARCHAR(8) NULL,
                    price DECIMAL(36, 18) NULL,
                    quantity DECIMAL(36, 18) NULL,
                    asset_type VARCHAR(8) NULL,
                    amount DECIMAL(36, 18) NULL,
                    PRIMARY KEY (sequence_id)
                )
                """);
        return new EngineState(jdbcTemplate);
    }

    /** 正常事件处理成功并 ack；重复事件被引擎丢弃但仍 ack，不阻塞后续消费。 */
    @Test
    void shouldAckNormalAndDuplicateEvents() throws Exception {
        EngineState state = newEngineState();
        EventConsumer consumer = new EventConsumer(state);
        Acknowledgment ack = mock(Acknowledgment.class);
        SequencedEvent deposit = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("61000"));
        String json = MAPPER.writeValueAsString(deposit);

        consumer.onEvent(json, ack);
        assertEquals(1, state.engine().getLastProcessedSequenceId());
        assertEquals(0, new BigDecimal("61000")
                .compareTo(state.engine().getAssets(2).get(AssetType.USD).getAvailable()));

        // 重复投递同一事件：引擎返回 DUPLICATE，照常 ack
        consumer.onEvent(json, ack);
        verify(ack, times(2)).acknowledge();
    }

    /** 缺号（GAP）时不 ack 并抛异常，绝不跳号处理。 */
    @Test
    void shouldNotAckOnGap() throws Exception {
        EngineState state = newEngineState();
        EventConsumer consumer = new EventConsumer(state);
        Acknowledgment ack = mock(Acknowledgment.class);
        SequencedEvent gap = SequencedEvent.deposit(3, 2, 1000L, 2,
                AssetType.USD, new BigDecimal("100"));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> consumer.onEvent(MAPPER.writeValueAsString(gap), ack));
        assertTrue(e.getMessage().contains("event gap at sequence 3"));
        verify(ack, never()).acknowledge();
        assertEquals(0, state.engine().getLastProcessedSequenceId());
    }

    /** 连续消费充值、卖单、买单，账本与对账结果正确。 */
    @Test
    void shouldProcessDepositAndMatchFromKafkaJson() throws Exception {
        EngineState state = newEngineState();
        EventConsumer consumer = new EventConsumer(state);
        Acknowledgment ack = mock(Acknowledgment.class);
        SequencedEvent[] events = {
                SequencedEvent.deposit(1, 0, 1000L, 2, AssetType.BTC, new BigDecimal("1")),
                SequencedEvent.deposit(2, 1, 1001L, 3, AssetType.USD, new BigDecimal("61000")),
                SequencedEvent.createOrder(3, 2, 1002L, 2, Direction.SELL,
                        new BigDecimal("60000"), new BigDecimal("1")),
                SequencedEvent.createOrder(4, 3, 1003L, 3, Direction.BUY,
                        new BigDecimal("60000"), new BigDecimal("1"))
        };
        for (SequencedEvent event : events) {
            consumer.onEvent(MAPPER.writeValueAsString(event), ack);
        }

        verify(ack, times(4)).acknowledge();
        assertEquals(4, state.engine().getLastProcessedSequenceId());
        assertTrue(state.engine().checkTotalZero());
        assertEquals(0, new BigDecimal("1000")
                .compareTo(state.engine().getAssets(3).get(AssetType.USD).getAvailable()));
        assertEquals(0, new BigDecimal("1")
                .compareTo(state.engine().getAssets(3).get(AssetType.BTC).getAvailable()));
    }
}
