package com.warpexchange.sequencer;

// JSON 解析工具：把响应体读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型与事件类型
import com.warpexchange.common.AssetType;
import com.warpexchange.common.event.EventType;
// 公共模型：定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// HTTP 媒体类型与 MockMvc 测试工具
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
// Spring Kafka 模板与发送回执：替身化后验证事件是否发出
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

// 金额类型、事件列表与模拟 Kafka 回执的并发类型
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CompletableFuture;

// 断言：相等 / 为假 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟 Kafka 模板并验证调用
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
// MockMvc 请求构造与状态断言
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 定序接口测试：验证三个写接口发号、落库、发 Kafka 的流水线与返回结构，
 * 以及投递失败时事件已经落库（落库在投递前）。
 */
class SequencerControllerTest {

    /** 共享的 JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 事件存储，每个测试重新创建。 */
    private EventStore eventStore;
    /** 定序器，每个测试重新创建。 */
    private Sequencer sequencer;
    /** Kafka 模板替身：测试不连接真实 Kafka，但走完整 EventProducer 序列化流程。 */
    private KafkaTemplate<String, String> kafkaTemplate;
    /** 事件生产者，每个测试重新创建。 */
    private EventProducer eventProducer;
    /** 被测的定序控制器。 */
    private SequencerController controller;
    /** 模拟 HTTP 请求的 MockMvc。 */
    private MockMvc mockMvc;

    /** 每个测试前重建控制器和依赖。 */
    @BeforeEach
    void setUp() {
        eventStore = new EventStore(TestDatabase.newJdbcTemplate());
        // 定序器从 0 开始
        sequencer = new Sequencer();
        @SuppressWarnings("unchecked")
        // Kafka 模板用替身
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        // 保存替身引用供断言
        kafkaTemplate = template;
        // 发送返回已完成的 future，模拟 broker 确认
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        // 用替身模板构造事件生产者
        eventProducer = new EventProducer(kafkaTemplate);
        // 构造被测控制器
        controller = new SequencerController(sequencer, eventStore, eventProducer);
        // 构建只挂控制器的独立 MockMvc
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    /**
     * 发 POST JSON 请求并断言 200，返回解析后的响应体。
     *
     * @param url  请求路径
     * @param body JSON 请求体
     * @return 响应体 JSON 树
     * @throws Exception 请求或解析失败
     */
    private JsonNode postJson(String url, String body) throws Exception {
        MvcResult result = mockMvc.perform(post(url)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
        // 解析响应体成 JSON 树
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    /** 充值：返回 accepted 与 sequenceId（不带 orderId），事件落库并发 Kafka。 */
    @Test
    void depositShouldSequencePersistAndPublish() throws Exception {
        JsonNode response = postJson("/internal/sequence/deposit",
                "{\"userId\":2,\"assetType\":\"USD\",\"amount\":1000}");

        // 断言 accepted 为 true
        assertTrue(response.get("accepted").asBoolean());
        assertEquals(1, response.get("sequenceId").asLong());
        assertFalse(response.has("orderId"));
        // 读出落库事件
        List<SequencedEvent> events = eventStore.loadAll();
        // 断言事件已落库一笔
        assertEquals(1, events.size());
        assertEquals(EventType.DEPOSIT, events.get(0).type());
        assertEquals(0, new BigDecimal("1000").compareTo(events.get(0).amount()));
        // 断言按 sequenceId 投递到 Kafka
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("1"), anyString());
    }

    /** 下单：返回 sequenceId 与 orderId（两者相等），事件落库为 CREATE_ORDER。 */
    @Test
    void createOrderShouldSequencePersistAndPublish() throws Exception {
        JsonNode response = postJson("/internal/sequence/orders",
                "{\"userId\":2,\"direction\":\"BUY\",\"price\":60000,\"quantity\":0.5}");

        // 断言 accepted 为 true
        assertTrue(response.get("accepted").asBoolean());
        assertEquals(1, response.get("sequenceId").asLong());
        assertEquals(1, response.get("orderId").asLong());
        // 读出落库事件
        List<SequencedEvent> events = eventStore.loadAll();
        // 断言事件已落库一笔
        assertEquals(1, events.size());
        assertEquals(EventType.CREATE_ORDER, events.get(0).type());
        assertEquals(2, events.get(0).userId());
        assertEquals(0, new BigDecimal("60000").compareTo(events.get(0).price()));
        assertEquals(0, new BigDecimal("0.5").compareTo(events.get(0).quantity()));
        // 断言按 sequenceId 投递到 Kafka
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("1"), anyString());
    }

    /** 撤单：返回的 orderId 是被撤的订单号，事件落库为 CANCEL_ORDER。 */
    @Test
    void cancelShouldSequencePersistAndPublish() throws Exception {
        JsonNode response = postJson("/internal/sequence/cancel",
                "{\"userId\":3,\"orderId\":42}");

        // 断言 accepted 为 true
        assertTrue(response.get("accepted").asBoolean());
        assertEquals(1, response.get("sequenceId").asLong());
        assertEquals(42, response.get("orderId").asLong());
        // 读出落库事件
        List<SequencedEvent> events = eventStore.loadAll();
        // 断言事件已落库一笔
        assertEquals(1, events.size());
        assertEquals(EventType.CANCEL_ORDER, events.get(0).type());
        assertEquals(42, events.get(0).orderId());
        // 断言按 sequenceId 投递到 Kafka
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("1"), anyString());
    }

    /** 发 Kafka 失败时抛异常，但事件已经先落库，后续可补发。 */
    @Test
    void eventShouldBePersistedBeforeKafkaSendFailure() {
        CompletableFuture<SendResult<String, String>> failed = new CompletableFuture<>();
        // 让 future 以异常完成，模拟 Kafka 投递失败
        failed.completeExceptionally(new RuntimeException("broker down"));
        @SuppressWarnings("unchecked")
        // 构造一个发送必失败的模板替身
        KafkaTemplate<String, String> brokenTemplate = mock(KafkaTemplate.class);
        // send 返回失败的 future
        when(brokenTemplate.send(anyString(), anyString(), anyString())).thenReturn(failed);
        // 用失败模板构造控制器
        SequencerController brokenController = new SequencerController(
                sequencer, eventStore, new EventProducer(brokenTemplate));

        // 断言投递失败向上抛异常
        assertThrows(IllegalStateException.class, () -> brokenController.deposit(
                new SequencerController.DepositRequest(2, AssetType.USD, new BigDecimal("100"))));

        // 落库在投递前：投递失败事件仍在库里
        assertEquals(1, eventStore.loadAll().size());
        assertEquals(1, eventStore.maxSequenceId());
    }
}
