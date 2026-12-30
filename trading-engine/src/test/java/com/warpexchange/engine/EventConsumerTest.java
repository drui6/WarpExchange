package com.warpexchange.engine;

// JSON 序列化：把定序事件转成 Kafka 消息体、把成交事件反序列化核对
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件、成交事件与已处理通知格式
import com.warpexchange.common.event.EventType;
import com.warpexchange.common.event.ProcessedEvent;
import com.warpexchange.common.event.SequencedEvent;
import com.warpexchange.common.event.TradeEvent;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring Kafka 模板与手动确认接口
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
// JdbcTemplate 与 H2 数据源：构造空事件表的 EngineState
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// 金额类型、模拟回执的并发类型与随机库名
import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

// 断言：相等 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：参数匹配、替身与调用次数验证
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 事件消费者测试：验证 JSON 反序列化、成交事件发布、手动 ack、
 * 重复事件照常确认、GAP 不确认以及成交发布失败不 ack。
 */
class EventConsumerTest {

    /** JSON 序列化工具，与生产端同一份事件格式。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 构造一个空事件表的引擎状态，模拟刚启动的独立引擎进程。 */
    private static EngineState newEngineState() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        // 使用 H2 内存数据库驱动
        dataSource.setDriverClassName("org.h2.Driver");
        // 每个测试用独立随机库名，MySQL 兼容模式
        dataSource.setUrl("jdbc:h2:mem:consumer_test_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        // H2 默认账号
        dataSource.setUsername("sa");
        // H2 空密码
        dataSource.setPassword("");
        // 构造 JdbcTemplate 操作内存库
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        // 建与 MySQL 同结构的 sequenced_events 事件表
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

    /** 构造消费者，注入引擎状态、成交事件生产者与 Kafka 模板。 */
    private static EventConsumer newConsumer(EngineState state,
                                             KafkaTemplate<String, String> kafkaTemplate) {
        return new EventConsumer(state, new TradeEventProducer(kafkaTemplate), kafkaTemplate);
    }

    /** 构造一个默认确认成功的 KafkaTemplate 替身。 */
    @SuppressWarnings("unchecked")
    private static KafkaTemplate<String, String> okKafkaTemplate() {
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        when(template.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        return template;
    }

    /** 正常事件处理成功并 ack；重复事件被引擎丢弃但仍 ack，不阻塞后续消费。 */
    @Test
    void shouldAckNormalAndDuplicateEvents() throws Exception {
        KafkaTemplate<String, String> kafkaTemplate = okKafkaTemplate();
        EngineState state = newEngineState();
        EventConsumer consumer = newConsumer(state, kafkaTemplate);
        Acknowledgment ack = mock(Acknowledgment.class);
        SequencedEvent deposit = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("61000"));
        String json = MAPPER.writeValueAsString(deposit);

        consumer.onEvent(json, ack);
        // 充值无成交，不发布成交事件；但处理完仍发一条已处理通知
        verify(kafkaTemplate, never()).send(eq(TradeEventProducer.TOPIC),
                anyString(), anyString());

        // 重复投递同一事件：引擎返回 DUPLICATE，照常 ack，已处理通知照发
        consumer.onEvent(json, ack);
        verify(ack, times(2)).acknowledge();
        verify(kafkaTemplate, times(2)).send(eq(EventConsumer.PROCESSED_TOPIC),
                eq("1"), anyString());
    }

    /** 缺号（GAP）时不 ack、不发布成交并抛异常，绝不跳号处理。 */
    @Test
    void shouldNotAckOnGap() throws Exception {
        KafkaTemplate<String, String> kafkaTemplate = okKafkaTemplate();
        EngineState state = newEngineState();
        EventConsumer consumer = newConsumer(state, kafkaTemplate);
        Acknowledgment ack = mock(Acknowledgment.class);
        SequencedEvent gap = SequencedEvent.deposit(3, 2, 1000L, 2,
                AssetType.USD, new BigDecimal("100"));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> consumer.onEvent(MAPPER.writeValueAsString(gap), ack));
        assertTrue(e.getMessage().contains("event gap at sequence 3"));
        verify(ack, never()).acknowledge();
        verify(kafkaTemplate, never()).send(eq(TradeEventProducer.TOPIC),
                anyString(), anyString());
        // 缺号状态没变，不发已处理通知
        verify(kafkaTemplate, never()).send(eq(EventConsumer.PROCESSED_TOPIC),
                anyString(), anyString());
    }

    /** 连续消费充值、卖单、买单，账本正确且成交事件在 ack 前发到 trade-events。 */
    @Test
    void shouldProcessDepositAndMatchFromKafkaJson() throws Exception {
        KafkaTemplate<String, String> kafkaTemplate = okKafkaTemplate();
        EngineState state = newEngineState();
        EventConsumer consumer = newConsumer(state, kafkaTemplate);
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

        // 成交事件带触发序号 4、吃单 4、挂单 3、价格 60000、数量 1 与事件时间
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq(TradeEventProducer.TOPIC), eq("4"), jsonCaptor.capture());
        TradeEvent trade = MAPPER.readValue(jsonCaptor.getValue(), TradeEvent.class);
        assertEquals(new TradeEvent(4, 4, 3, new BigDecimal("60000"),
                new BigDecimal("1"), 1003L), trade);

        // 每个已处理事件（含挂单、充值）都发了通知，4 号通知带序号与类型
        verify(kafkaTemplate, times(4)).send(eq(EventConsumer.PROCESSED_TOPIC),
                anyString(), anyString());
        ArgumentCaptor<String> processedCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafkaTemplate).send(eq(EventConsumer.PROCESSED_TOPIC), eq("4"),
                processedCaptor.capture());
        ProcessedEvent processed = MAPPER.readValue(processedCaptor.getValue(),
                ProcessedEvent.class);
        assertEquals(new ProcessedEvent(4, EventType.CREATE_ORDER), processed);
    }

    /** 成交事件发布失败时抛异常且不 ack，原事件可被重投。 */
    @Test
    void shouldNotAckWhenTradePublishFails() throws Exception {
        KafkaTemplate<String, String> kafkaTemplate = okKafkaTemplate();
        CompletableFuture<Object> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("broker down"));
        when(kafkaTemplate.send(eq(TradeEventProducer.TOPIC), eq("4"), anyString()))
                .thenReturn((CompletableFuture) failed);
        EngineState state = newEngineState();
        EventConsumer consumer = newConsumer(state, kafkaTemplate);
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
            if (event.sequenceId() == 4) {
                assertThrows(IllegalStateException.class,
                        () -> consumer.onEvent(MAPPER.writeValueAsString(event), ack));
                break;
            }
            consumer.onEvent(MAPPER.writeValueAsString(event), ack);
        }
        // 前三条已 ack，触发成交的第 4 条未 ack，成交发布失败时已处理通知也不发
        verify(ack, times(3)).acknowledge();
        verify(kafkaTemplate, never()).send(eq(EventConsumer.PROCESSED_TOPIC),
                eq("4"), anyString());
    }

    /** 已处理通知发布失败时抛异常且不 ack，原事件重投后靠引擎去重不会重复成交。 */
    @Test
    void shouldNotAckWhenProcessedPublishFails() throws Exception {
        KafkaTemplate<String, String> kafkaTemplate = okKafkaTemplate();
        CompletableFuture<Object> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("broker down"));
        when(kafkaTemplate.send(eq(EventConsumer.PROCESSED_TOPIC), eq("1"), anyString()))
                .thenReturn((CompletableFuture) failed);
        EngineState state = newEngineState();
        EventConsumer consumer = newConsumer(state, kafkaTemplate);
        Acknowledgment ack = mock(Acknowledgment.class);
        SequencedEvent deposit = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100"));

        assertThrows(Exception.class,
                () -> consumer.onEvent(MAPPER.writeValueAsString(deposit), ack));
        verify(ack, never()).acknowledge();
        // 事件本身已处理，只是通知没发出去
        assertEquals(1, state.engine().getLastProcessedSequenceId());
    }
}
