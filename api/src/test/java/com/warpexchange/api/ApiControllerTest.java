package com.warpexchange.api;

// JSON 解析工具：把响应体读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// 被测依赖：交易引擎、行情服务与定序器
import com.warpexchange.engine.TradingEngine;
import com.warpexchange.quotation.QuotationService;
import com.warpexchange.sequencer.Sequencer;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// HTTP 媒体类型与 MockMvc 测试工具
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
// Spring Kafka 模板：替身化后验证事件是否发出
import org.springframework.kafka.core.KafkaTemplate;
// WebSocket 文本消息与会话：验证下单、撤单后触发推送
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
// Mockito：捕获推送消息内容
import org.mockito.ArgumentCaptor;
// 模拟 Kafka 发送回执的 CompletableFuture
import java.util.concurrent.CompletableFuture;

// 断言：相等 / 为假 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟 WebSocket 会话、Kafka 模板并验证调用次数与参数
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
// MockMvc 请求构造与结果断言
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 接口层测试：用 MockMvc 走完整 HTTP 流程（注册登录 → 充值 → 下单 → 撤单 → 查资产盘口）。
 */
class ApiControllerTest {

    /** 共享的 JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 用户服务，每个测试重新创建。 */
    private UserService userService;
    /** 定序器，每个测试重新创建。 */
    private Sequencer sequencer;
    /** 交易引擎，每个测试重新创建。 */
    private TradingEngine engine;
    /** 行情服务，每个测试重新创建。 */
    private QuotationService quotationService;
    /** 行情推送处理器，每个测试重新创建。 */
    private MarketWebSocketHandler marketHandler;
    /** 事件存储，每个测试重新创建，与用户服务共用同一个内存库。 */
    private EventStore eventStore;
    /** Kafka 模板替身：测试不连接真实 Kafka，但走完整 EventProducer 序列化流程。 */
    private KafkaTemplate<String, String> kafkaTemplate;
    /** 事件生产者，每个测试重新创建。 */
    private EventProducer eventProducer;
    /** 模拟的浏览器 WebSocket 会话，用来验证推送是否触发。 */
    private WebSocketSession marketSession;
    /** 模拟 HTTP 请求的 MockMvc。 */
    private MockMvc mockMvc;
    /** 预注册的卖家 alice 的登录 token。 */
    private String aliceToken;
    /** 预注册的买家 bob 的登录 token。 */
    private String bobToken;

    /** 每个测试前重建控制器和依赖，并注册 alice、bob 两个用户拿到 token。 */
    @BeforeEach
    void setUp() throws Exception {
        var jdbcTemplate = TestDatabase.newJdbcTemplate();
        userService = new UserService(jdbcTemplate);
        eventStore = new EventStore(jdbcTemplate);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        kafkaTemplate = template;
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        eventProducer = new EventProducer(kafkaTemplate);
        sequencer = new Sequencer();
        engine = new TradingEngine();
        quotationService = new QuotationService();
        marketHandler = new MarketWebSocketHandler(engine, quotationService);
        // 模拟一个在线页面连上行情推送，建立连接时会先收到一份初始快照
        marketSession = mock(WebSocketSession.class);
        when(marketSession.isOpen()).thenReturn(true);
        marketHandler.afterConnectionEstablished(marketSession);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ApiController(userService, sequencer, engine,
                        quotationService, marketHandler, eventStore, eventProducer))
                .build();
        userService.register("alice@example.com", "secret123");
        userService.register("bob@example.com", "secret123");
        aliceToken = userService.login("alice@example.com", "secret123").token();
        bobToken = userService.login("bob@example.com", "secret123").token();
    }

    /**
     * 拼出 Authorization 头的值。
     *
     * @param token 登录 token
     * @return "Bearer &lt;token&gt;"
     */
    private static String bearer(String token) {
        return "Bearer " + token;
    }

    /**
     * 发 POST JSON 请求并断言状态码，返回解析后的响应体。
     *
     * @param url            请求路径
     * @param token          登录 token，可为 null（不带 Authorization 头）
     * @param body           JSON 请求体，可为 null（无请求体）
     * @param expectedStatus 期望 HTTP 状态码
     * @return 响应体 JSON 树
     */
    private JsonNode postJson(String url, String token, String body, int expectedStatus)
            throws Exception {
        var builder = post(url);
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        String responseBody = result.getResponse().getContentAsString();
        return responseBody.isEmpty() ? MAPPER.nullNode() : MAPPER.readTree(responseBody);
    }

    /**
     * 发 GET 请求并断言状态码，返回解析后的响应体。
     *
     * @param url            请求路径
     * @param token          登录 token，可为 null
     * @param expectedStatus 期望 HTTP 状态码
     * @return 响应体 JSON 树
     */
    private JsonNode getJson(String url, String token, int expectedStatus) throws Exception {
        var builder = get(url);
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    /** 注册和登录接口：成功返回用户信息与 token，重复注册和密码错误返回 400。 */
    @Test
    void registerAndLoginEndpointsShouldWork() throws Exception {
        JsonNode registered = postJson("/api/register", null,
                "{\"email\":\"Carol@Example.com\",\"password\":\"secret123\"}", 200);
        assertEquals("carol@example.com", registered.get("email").asText());
        assertTrue(registered.get("userId").asLong() >= 2);

        JsonNode login = postJson("/api/login", null,
                "{\"email\":\"carol@example.com\",\"password\":\"secret123\"}", 200);
        assertFalse(login.get("token").asText().isBlank());
        assertEquals(registered.get("userId").asLong(), login.get("userId").asLong());

        // 重复注册、密码错误都返回 400
        postJson("/api/register", null,
                "{\"email\":\"carol@example.com\",\"password\":\"secret123\"}", 400);
        postJson("/api/login", null,
                "{\"email\":\"carol@example.com\",\"password\":\"wrong-pass\"}", 400);
    }

    /** 受保护接口缺少或携带无效 token 时返回 401，盘口接口公开可访问。 */
    @Test
    void protectedEndpointsShouldRejectMissingOrInvalidToken() throws Exception {
        getJson("/api/assets", null, 401);
        getJson("/api/assets", "bad-token", 401);
        getJson("/api/orders", null, 401);
        postJson("/api/deposit", null,
                "{\"assetType\":\"USD\",\"amount\":1000}", 401);
        postJson("/api/orders/1/cancel", null, null, 401);
        // 盘口是公开接口，不带 token 也能看
        getJson("/api/orderbook", null, 200);
    }

    /** 充值入账；金额非正或缺少资产类型返回 400，且非法请求不消耗定序号、不进引擎。 */
    @Test
    void depositShouldCreditAssetsAndRejectNonPositiveAmountBeforeSequencer() throws Exception {
        JsonNode assets = postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"USD\",\"amount\":10000}", 200);
        assertEquals(2, assets.size());
        JsonNode usd = assets.get(0);
        assertEquals("USD", usd.get("type").asText());
        assertEquals(0, new java.math.BigDecimal("10000")
                .compareTo(usd.get("available").decimalValue()));

        long sequenceBefore = sequencer.getLastSequenceId();
        long processedBefore = engine.getLastProcessedSequenceId();
        // 金额非法在 Controller 就被拒，绝不进定序器
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":0}", 400);
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":-5}", 400);
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\"}", 400);
        postJson("/api/deposit", aliceToken, "{\"amount\":100}", 400);
        assertEquals(sequenceBefore, sequencer.getLastSequenceId());
        assertEquals(processedBefore, engine.getLastProcessedSequenceId());

        JsonNode after = getJson("/api/assets", aliceToken, 200);
        assertEquals(0, new java.math.BigDecimal("10000")
                .compareTo(after.get(0).get("available").decimalValue()));
    }

    /** 下单参数校验：价格非正、数量非正、缺方向或缺价格都返回 400 且不消耗定序号。 */
    @Test
    void createOrderShouldValidateFieldsBeforeSequencer() throws Exception {
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":10000}", 200);
        long sequenceBefore = sequencer.getLastSequenceId();
        long processedBefore = engine.getLastProcessedSequenceId();

        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":0,\"quantity\":1}", 400);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":100,\"quantity\":-1}", 400);
        postJson("/api/orders", aliceToken,
                "{\"price\":100,\"quantity\":1}", 400);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"quantity\":1}", 400);

        assertEquals(sequenceBefore, sequencer.getLastSequenceId());
        assertEquals(processedBefore, engine.getLastProcessedSequenceId());
    }

    /** 完整交易流程：卖家挂单、盘口可见、买家吃单按 Maker 价成交、双方资产正确。 */
    @Test
    void fullTradingFlowThroughHttpShouldMatchAndSettle() throws Exception {
        // 卖家 alice 充 1 BTC，买家 bob 充 61000 USD
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"BTC\",\"amount\":1}", 200);
        postJson("/api/deposit", bobToken, "{\"assetType\":\"USD\",\"amount\":61000}", 200);

        // alice 挂卖单 60000 卖 1 BTC
        JsonNode sell = postJson("/api/orders", aliceToken,
                "{\"direction\":\"SELL\",\"price\":60000,\"quantity\":1}", 200);
        assertTrue(sell.get("success").asBoolean());
        assertEquals("OPEN", sell.get("order").get("status").asText());
        assertEquals(0, sell.get("matches").size());

        // 盘口公开可见卖单
        JsonNode book = getJson("/api/orderbook", null, 200);
        assertEquals(1, book.get("sellOrders").size());
        assertEquals(0, book.get("buyOrders").size());

        // bob 出 61000 买 1 BTC，按 60000 成交
        JsonNode buy = postJson("/api/orders", bobToken,
                "{\"direction\":\"BUY\",\"price\":61000,\"quantity\":1}", 200);
        assertTrue(buy.get("success").asBoolean());
        assertEquals("FULLY_FILLED", buy.get("order").get("status").asText());
        assertEquals(1, buy.get("matches").size());
        JsonNode match = buy.get("matches").get(0);
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(match.get("price").decimalValue()));
        assertEquals(sell.get("order").get("orderId").asLong(),
                match.get("makerOrderId").asLong());

        // 验资产：bob 剩 1000 USD 和 1 BTC；alice 得 60000 USD
        JsonNode bobAssets = getJson("/api/assets", bobToken, 200);
        assertEquals(0, new java.math.BigDecimal("1000")
                .compareTo(bobAssets.get(0).get("available").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("1")
                .compareTo(bobAssets.get(1).get("available").decimalValue()));
        JsonNode aliceAssets = getJson("/api/assets", aliceToken, 200);
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(aliceAssets.get(0).get("available").decimalValue()));
        assertTrue(engine.checkTotalZero());
    }

    /** 余额不足下单返回 200 但 success=false，order 为 null，不产生活动订单。 */
    @Test
    void insufficientBalanceShouldReturnSuccessFalse() throws Exception {
        JsonNode result = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":60000,\"quantity\":1}", 200);

        assertFalse(result.get("success").asBoolean());
        assertTrue(result.get("order").isNull());
        assertEquals(0, result.get("matches").size());
        assertEquals(0, getJson("/api/orders", aliceToken, 200).size());
    }

    /** 撤自己的挂单返回 cancelled=true，订单移除且冻结 USD 退回。 */
    @Test
    void cancelOwnRestingOrderShouldReturnCancelledTrueAndRefund() throws Exception {
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        JsonNode created = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        long orderId = created.get("order").get("orderId").asLong();

        JsonNode cancelled = postJson("/api/orders/" + orderId + "/cancel",
                aliceToken, null, 200);

        assertTrue(cancelled.get("cancelled").asBoolean());
        assertEquals(orderId, cancelled.get("orderId").asLong());
        assertEquals(0, getJson("/api/orders", aliceToken, 200).size());
        JsonNode assets = getJson("/api/assets", aliceToken, 200);
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(assets.get(0).get("available").decimalValue()));
        assertTrue(engine.checkTotalZero());
    }

    /** 撤不存在的订单返回 cancelled=false（修复前会误报 true）。 */
    @Test
    void cancelMissingOrderShouldReturnCancelledFalse() throws Exception {
        JsonNode result = postJson("/api/orders/9999/cancel", aliceToken, null, 200);

        assertFalse(result.get("cancelled").asBoolean());
    }

    /** 撤别人的订单返回 cancelled=false，订单保留且总账平衡。 */
    @Test
    void cancelAnotherUsersOrderShouldReturnCancelledFalseAndKeepOrder() throws Exception {
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        JsonNode created = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        long orderId = created.get("order").get("orderId").asLong();

        // bob 试图撤 alice 的单
        JsonNode result = postJson("/api/orders/" + orderId + "/cancel",
                bobToken, null, 200);

        assertFalse(result.get("cancelled").asBoolean());
        // alice 的订单还在，冻结资产原封不动
        assertEquals(1, getJson("/api/orders", aliceToken, 200).size());
        assertTrue(engine.checkTotalZero());
    }

    /** 活动订单查询只返回当前用户自己的订单。 */
    @Test
    void ordersEndpointShouldListOnlyOwnActiveOrders() throws Exception {
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);

        JsonNode aliceOrders = getJson("/api/orders", aliceToken, 200);
        JsonNode bobOrders = getJson("/api/orders", bobToken, 200);

        assertEquals(1, aliceOrders.size());
        assertEquals("BUY", aliceOrders.get(0).get("direction").asText());
        assertEquals(0, bobOrders.size());
    }

    /** 没有成交时 ticker 最新价为空字符串，K 线为空列表。 */
    @Test
    void tickerAndKLinesShouldBeEmptyBeforeAnyTrade() throws Exception {
        JsonNode ticker = getJson("/api/ticker", null, 200);
        assertEquals("BTC/USD", ticker.get("symbol").asText());
        assertEquals("", ticker.get("lastPrice").asText());
        assertEquals(0, getJson("/api/klines?interval=MINUTE", null, 200).size());
    }

    /** 成交后行情接口：ticker 显示最新成交价，K 线开高低收一致、成交量 1、笔数 1。 */
    @Test
    void kLinesShouldAggregateTicksFromMatches() throws Exception {
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"BTC\",\"amount\":1}", 200);
        postJson("/api/deposit", bobToken, "{\"assetType\":\"USD\",\"amount\":61000}", 200);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"SELL\",\"price\":60000,\"quantity\":1}", 200);
        postJson("/api/orders", bobToken,
                "{\"direction\":\"BUY\",\"price\":61000,\"quantity\":1}", 200);

        JsonNode ticker = getJson("/api/ticker", null, 200);
        assertEquals("60000", ticker.get("lastPrice").asText());

        JsonNode kLines = getJson("/api/klines?interval=MINUTE", null, 200);
        assertEquals(1, kLines.size());
        JsonNode kLine = kLines.get(0);
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(kLine.get("open").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(kLine.get("high").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(kLine.get("low").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(kLine.get("close").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("1")
                .compareTo(kLine.get("volume").decimalValue()));
        assertEquals(1, kLine.get("tradeCount").asLong());
    }

    /** 一单吃多档时每笔成交各喂一个 Tick，K 线聚合成开高低收与累计成交量。 */
    @Test
    void kLinesShouldRecordEveryMatchAsTickAndClampLimit() throws Exception {
        // 卖家 bob 分两笔挂 60000 和 61000，各 1 BTC；买家 alice 充 124000 USD（62000 × 2）
        postJson("/api/deposit", bobToken, "{\"assetType\":\"BTC\",\"amount\":2}", 200);
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":124000}", 200);
        postJson("/api/orders", bobToken,
                "{\"direction\":\"SELL\",\"price\":60000,\"quantity\":1}", 200);
        postJson("/api/orders", bobToken,
                "{\"direction\":\"SELL\",\"price\":61000,\"quantity\":1}", 200);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":62000,\"quantity\":2}", 200);

        assertEquals("61000", getJson("/api/ticker", null, 200).get("lastPrice").asText());
        JsonNode kLines = getJson("/api/klines?interval=MINUTE", null, 200);
        assertEquals(1, kLines.size());
        JsonNode kLine = kLines.get(0);
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(kLine.get("open").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("61000")
                .compareTo(kLine.get("high").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("60000")
                .compareTo(kLine.get("low").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("61000")
                .compareTo(kLine.get("close").decimalValue()));
        assertEquals(0, new java.math.BigDecimal("2")
                .compareTo(kLine.get("volume").decimalValue()));
        assertEquals(2, kLine.get("tradeCount").asLong());

        // limit 小于 1 时按 1 处理，仍然返回一根
        assertEquals(1, getJson("/api/klines?interval=MINUTE&limit=0", null, 200).size());
    }

    /** 注册响应不泄露密码哈希和明文密码。 */
    @Test
    void responseShouldNotLeakPasswordHash() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"dave@example.com\",\"password\":\"secret123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("dave@example.com"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertFalse(body.contains("passwordHash"));
        assertFalse(body.contains("secret123"));
    }

    /** 下单和撤单各广播一次快照；充值和参数校验失败不广播。 */
    @Test
    void createAndCancelOrderShouldBroadcastMarketSnapshot() throws Exception {
        // 连接建立时已推过一份初始快照
        verify(marketSession, times(1)).sendMessage(any(TextMessage.class));

        // 充值不改变盘口和行情，不广播
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        verify(marketSession, times(1)).sendMessage(any(TextMessage.class));

        // 下单后广播一次
        JsonNode created = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        verify(marketSession, times(2)).sendMessage(any(TextMessage.class));

        // 撤单后再广播一次
        long orderId = created.get("order").get("orderId").asLong();
        postJson("/api/orders/" + orderId + "/cancel", aliceToken, null, 200);
        verify(marketSession, times(3)).sendMessage(any(TextMessage.class));
    }

    /** 三个写接口都在处理前把事件落库，非法请求不落库。 */
    @Test
    void writeEndpointsShouldPersistSequencedEventsBeforeProcessing() throws Exception {
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        JsonNode created = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        long orderId = created.get("order").get("orderId").asLong();
        postJson("/api/orders/" + orderId + "/cancel", aliceToken, null, 200);
        // 非法金额在 Controller 就被拒，不消耗序号也不落库
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":0}", 400);

        var events = eventStore.loadAll();
        assertEquals(3, events.size());
        assertEquals("DEPOSIT", events.get(0).type().name());
        assertEquals("CREATE_ORDER", events.get(1).type().name());
        assertEquals("CANCEL_ORDER", events.get(2).type().name());
        assertEquals(3, eventStore.maxSequenceId());
        assertEquals(events.get(1).sequenceId(), events.get(1).orderId());
        // 三条事件也都同步发到了 Kafka，key 为递增的 sequenceId
        verify(kafkaTemplate, times(3))
                .send(eq(EventProducer.TOPIC), anyString(), anyString());
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("1"), anyString());
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("2"), anyString());
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("3"), anyString());
    }

    /** DECIMAL(36,18) 带来的 18 位尾零在 HTTP 与 WebSocket 输出中都不出现，且不变成科学计数法。 */
    @Test
    void amountFieldsShouldStripTrailingZeros() throws Exception {
        // 充值金额、价格、数量都带 18 位尾零，模拟 MySQL DECIMAL(36,18) 读回的 scale
        postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"BTC\",\"amount\":1.000000000000000000}", 200);
        String assetsBody = mockMvc.perform(get("/api/assets").header("Authorization", bearer(aliceToken)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(assetsBody.contains("\"available\":1"), assetsBody);
        assertFalse(assetsBody.contains("000000000000000000"), assetsBody);

        postJson("/api/deposit", bobToken,
                "{\"assetType\":\"USD\",\"amount\":60000.000000000000000000}", 200);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"SELL\",\"price\":60000.000000000000000000,"
                        + "\"quantity\":1.000000000000000000}", 200);
        postJson("/api/orders", bobToken,
                "{\"direction\":\"BUY\",\"price\":60000.000000000000000000,"
                        + "\"quantity\":1.000000000000000000}", 200);

        // 资产、订单、盘口、K 线、最新价统一去尾零
        for (String url : new String[]{"/api/assets", "/api/orders", "/api/orderbook",
                "/api/klines?interval=MINUTE", "/api/ticker"}) {
            String body = mockMvc.perform(get(url).header("Authorization", bearer(bobToken)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertFalse(body.contains("000000000000000000"), url + " -> " + body);
            assertFalse(body.contains("6E+4"), url + " -> " + body);
        }
        assertEquals("60000", new ObjectMapper().readTree(
                mockMvc.perform(get("/api/ticker")).andReturn().getResponse().getContentAsString())
                .get("lastPrice").asText());

        // WebSocket 快照里的最新价同样不带尾零
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(marketSession, org.mockito.Mockito.atLeastOnce()).sendMessage(captor.capture());
        String lastSnapshot = captor.getAllValues().get(captor.getAllValues().size() - 1).getPayload();
        assertTrue(lastSnapshot.contains("\"lastPrice\":\"60000\""), lastSnapshot);
        assertFalse(lastSnapshot.contains("000000000000000000"), lastSnapshot);
    }
}
