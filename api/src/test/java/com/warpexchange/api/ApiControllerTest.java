package com.warpexchange.api;

// JSON 解析工具：把响应体读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向、定序事件
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.event.SequencedEvent;
// 定序器
import com.warpexchange.sequencer.Sequencer;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// Mockito：捕获推送消息内容
import org.mockito.ArgumentCaptor;
// HTTP 媒体类型与 MockMvc 测试工具
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
// Spring Kafka 模板：替身化后验证事件是否发出
import org.springframework.kafka.core.KafkaTemplate;
// Redis 字符串模板：测试替身类型
import org.springframework.data.redis.core.StringRedisTemplate;
// WebSocket 文本消息与会话：验证下单、撤单后触发推送
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

// 金额类型、动态列表、模拟 Kafka 发送回执的并发类型与内存 Redis 存储
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

// 断言：相等 / 为假 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟 WebSocket 会话、Kafka 模板与引擎客户端并验证调用次数与参数
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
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
 * API 接口层测试：用 MockMvc 走完整 HTTP 流程（注册登录 → 写请求异步受理 → 查引擎 → 读 Redis 行情快照）。
 * API 进程内无交易引擎与行情计算，引擎查询由 EngineClient 替身模拟，行情接口读 Redis 快照替身。
 */
class ApiControllerTest {

    /** 共享的 JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 模拟 Redis 的内存存储：登录 session 与行情快照共用。 */
    private Map<String, String> redisStore;
    /** Redis 字符串模板替身，测试不依赖本机 Redis。 */
    private StringRedisTemplate redisTemplate;
    /** 用户服务，每个测试重新创建。 */
    private UserService userService;
    /** 定序器，每个测试重新创建。 */
    private Sequencer sequencer;
    /** 引擎查询客户端替身：模拟独立引擎的资产、订单、盘口查询。 */
    private EngineClient engineClient;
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
    /** 模拟引擎里 alice 的活动订单。 */
    private List<ApiController.OrderView> aliceOrders;
    /** 模拟引擎里 bob 的活动订单。 */
    private List<ApiController.OrderView> bobOrders;
    /** 预注册的卖家 alice 的登录 token。 */
    private String aliceToken;
    /** 预注册的买家 bob 的登录 token。 */
    private String bobToken;

    /** 每个测试前重建控制器和依赖，并注册 alice、bob 两个用户拿到 token。 */
    @BeforeEach
    void setUp() throws Exception {
        var jdbcTemplate = TestDatabase.newJdbcTemplate();
        // 登录态与行情快照走同一个 Redis 替身，测试不依赖本机 Redis
        redisStore = new ConcurrentHashMap<>();
        redisTemplate = TestRedis.newTemplate(redisStore);
        userService = new UserService(jdbcTemplate, redisTemplate);
        eventStore = new EventStore(jdbcTemplate);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
        kafkaTemplate = template;
        when(kafkaTemplate.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        eventProducer = new EventProducer(kafkaTemplate);
        sequencer = new Sequencer();
        engineClient = mock(EngineClient.class);
        aliceOrders = new ArrayList<>();
        bobOrders = new ArrayList<>();
        when(engineClient.assets(anyLong())).thenAnswer(inv -> List.of(
                new ApiController.AssetView(AssetType.USD,
                        new BigDecimal("10000"), BigDecimal.ZERO),
                new ApiController.AssetView(AssetType.BTC,
                        BigDecimal.ZERO, BigDecimal.ZERO)));
        when(engineClient.orders(anyLong())).thenAnswer(inv -> {
            long userId = inv.getArgument(0);
            if (userId == 2) {
                return aliceOrders;
            }
            return userId == 3 ? bobOrders : List.of();
        });
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of()));
        marketHandler = new MarketWebSocketHandler(redisTemplate);
        marketSession = mock(WebSocketSession.class);
        when(marketSession.isOpen()).thenReturn(true);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ApiController(userService, sequencer,
                        marketHandler, eventStore, eventProducer,
                        engineClient, redisTemplate))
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

    /**
     * 往 Redis 替身里写一份行情快照，模拟 quotation 进程发布的结果。
     *
     * @param lastPrice    最新成交价
     * @param minuteKLines MINUTE 周期 K 线 JSON 数组
     */
    private void publishSnapshot(String lastPrice, String minuteKLines) {
        redisStore.put(MarketWebSocketHandler.SNAPSHOT_KEY,
                "{\"type\":\"market\",\"lastPrice\":\"" + lastPrice + "\","
                        + "\"buyOrders\":[],\"sellOrders\":[],"
                        + "\"klines\":{\"SECOND\":[],\"MINUTE\":" + minuteKLines
                        + ",\"HOUR\":[],\"DAY\":[]}}");
    }

    /** 构造一条模拟引擎里的活动订单视图。 */
    private static ApiController.OrderView orderView(long orderId, long userId,
                                                     BigDecimal price, BigDecimal quantity) {
        return new ApiController.OrderView(orderId, userId, Direction.BUY,
                price, quantity, quantity, "OPEN", 1000L);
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

    /** 充值异步受理：返回 accepted 与事件序号，非法参数不进定序器、不落库。 */
    @Test
    void depositShouldAcceptEventAndRejectNonPositiveAmountBeforeSequencer() throws Exception {
        JsonNode accepted = postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"USD\",\"amount\":10000}", 200);
        assertTrue(accepted.get("accepted").asBoolean());
        assertEquals(1, accepted.get("sequenceId").asLong());
        assertEquals(1, eventStore.loadAll().size());

        long sequenceBefore = sequencer.getLastSequenceId();
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":0}", 400);
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":-5}", 400);
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\"}", 400);
        postJson("/api/deposit", aliceToken, "{\"amount\":100}", 400);
        assertEquals(sequenceBefore, sequencer.getLastSequenceId());
        assertEquals(1, eventStore.loadAll().size());

        // 资产查询转发给引擎客户端，且带上鉴权后的 userId
        JsonNode assets = getJson("/api/assets", aliceToken, 200);
        assertEquals(2, assets.size());
        assertEquals("USD", assets.get(0).get("type").asText());
        verify(engineClient).assets(2);
    }

    /** 下单参数校验：价格非正、数量非正、缺方向或缺价格都返回 400 且不消耗定序号。 */
    @Test
    void createOrderShouldValidateFieldsBeforeSequencer() throws Exception {
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":0,\"quantity\":1}", 400);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":100,\"quantity\":-1}", 400);
        postJson("/api/orders", aliceToken,
                "{\"price\":100,\"quantity\":1}", 400);
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"quantity\":1}", 400);

        assertEquals(0, sequencer.getLastSequenceId());
        assertTrue(eventStore.loadAll().isEmpty());
    }

    /** 三个写接口都在返回受理前落库并发 Kafka，事件链与主题 key 正确。 */
    @Test
    void writeEndpointsShouldPersistAndPublishSequencedEventsBeforeReturning() throws Exception {
        aliceOrders.add(orderView(42, 2, new BigDecimal("59000"), new BigDecimal("1")));
        JsonNode deposit = postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        JsonNode created = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        JsonNode cancelled = postJson("/api/orders/42/cancel", aliceToken, null, 200);

        assertEquals(1, deposit.get("sequenceId").asLong());
        assertEquals(2, created.get("sequenceId").asLong());
        assertEquals(3, cancelled.get("sequenceId").asLong());
        assertTrue(cancelled.get("cancelled").asBoolean());

        var events = eventStore.loadAll();
        assertEquals(3, events.size());
        assertEquals("DEPOSIT", events.get(0).type().name());
        assertEquals("CREATE_ORDER", events.get(1).type().name());
        assertEquals("CANCEL_ORDER", events.get(2).type().name());
        assertEquals(0, events.get(0).previousId());
        assertEquals(1, events.get(1).previousId());
        assertEquals(2, events.get(2).previousId());
        assertEquals(3, eventStore.maxSequenceId());
        assertEquals(events.get(1).sequenceId(), events.get(1).orderId());
        // 三条事件也都同步发到了 Kafka，key 为递增的 sequenceId
        verify(kafkaTemplate, times(3))
                .send(eq(EventProducer.TOPIC), anyString(), anyString());
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("1"), anyString());
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("2"), anyString());
        verify(kafkaTemplate).send(eq(EventProducer.TOPIC), eq("3"), anyString());
    }

    /** 撤单受理前先向引擎查自己的活动订单，别人的单和不存在的单都返回 cancelled=false。 */
    @Test
    void cancelOrderShouldCheckOwnActiveOrdersViaEngineClient() throws Exception {
        aliceOrders.add(orderView(42, 2, new BigDecimal("59000"), new BigDecimal("1")));

        JsonNode own = postJson("/api/orders/42/cancel", aliceToken, null, 200);
        assertTrue(own.get("cancelled").asBoolean());
        verify(engineClient).orders(2);

        JsonNode other = postJson("/api/orders/42/cancel", bobToken, null, 200);
        assertFalse(other.get("cancelled").asBoolean());
        verify(engineClient).orders(3);

        JsonNode missing = postJson("/api/orders/9999/cancel", aliceToken, null, 200);
        assertFalse(missing.get("cancelled").asBoolean());
    }

    /** 查询接口直接转发引擎客户端：订单只返回引擎给出的当前用户列表，盘口公开。 */
    @Test
    void queryEndpointsShouldDelegateToEngineClient() throws Exception {
        aliceOrders.add(orderView(42, 2, new BigDecimal("59000"), new BigDecimal("1")));
        ApiController.OrderView bookOrder = orderView(43, 3,
                new BigDecimal("60000"), new BigDecimal("0.5"));
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of(bookOrder)));

        JsonNode aliceOrdersJson = getJson("/api/orders", aliceToken, 200);
        assertEquals(1, aliceOrdersJson.size());
        assertEquals("BUY", aliceOrdersJson.get(0).get("direction").asText());
        assertEquals(0, getJson("/api/orders", bobToken, 200).size());
        JsonNode book = getJson("/api/orderbook", null, 200);
        assertEquals(0, book.get("buyOrders").size());
        assertEquals(1, book.get("sellOrders").size());
        assertEquals(0, new BigDecimal("60000").compareTo(
                book.get("sellOrders").get(0).get("price").decimalValue()));
    }

    /** Redis 里还没有快照时：ticker 最新价为空字符串，K 线为空数组，非法周期也返回空数组而非 400。 */
    @Test
    void tickerAndKLinesShouldBeEmptyWithoutSnapshot() throws Exception {
        JsonNode ticker = getJson("/api/ticker", null, 200);
        assertEquals("", ticker.get("lastPrice").asText());
        assertEquals(0, getJson("/api/klines?interval=MINUTE", null, 200).size());
        assertEquals(0, getJson("/api/klines?interval=BAD", null, 200).size());
    }

    /** 行情接口读 Redis 快照：ticker 返回最新价，klines 按周期返回快照里的 K 线。 */
    @Test
    void tickerAndKLinesShouldReadSnapshotFromRedis() throws Exception {
        publishSnapshot("61000",
                "[{\"startTime\":1700000000000,\"open\":\"60000\",\"high\":\"61000\","
                        + "\"low\":\"60000\",\"close\":\"61000\",\"volume\":\"2\",\"tradeCount\":2}]");

        assertEquals("61000", getJson("/api/ticker", null, 200).get("lastPrice").asText());
        JsonNode kLines = getJson("/api/klines?interval=MINUTE", null, 200);
        assertEquals(1, kLines.size());
        JsonNode kLine = kLines.get(0);
        // 快照里的金额是字符串，按文本解析后比较数值
        assertEquals(0, new BigDecimal("60000").compareTo(new BigDecimal(kLine.get("open").asText())));
        assertEquals(0, new BigDecimal("61000").compareTo(new BigDecimal(kLine.get("high").asText())));
        assertEquals(0, new BigDecimal("60000").compareTo(new BigDecimal(kLine.get("low").asText())));
        assertEquals(0, new BigDecimal("61000").compareTo(new BigDecimal(kLine.get("close").asText())));
        assertEquals(0, new BigDecimal("2").compareTo(new BigDecimal(kLine.get("volume").asText())));
        assertEquals(2, kLine.get("tradeCount").asLong());

        // limit 参数保留兼容页面，快照里固定 60 根，传 0 仍返回快照内容
        assertEquals(1, getJson("/api/klines?interval=MINUTE&limit=0", null, 200).size());
        // 非法周期返回空数组，不再是 Spring 默认 400
        assertEquals(0, getJson("/api/klines?interval=BAD", null, 200).size());
    }

    /** DECIMAL(36,18) 带来的 18 位尾零在 HTTP 与 WebSocket 输出中都不出现，且不变成科学计数法。 */
    @Test
    void amountFieldsShouldStripTrailingZeros() throws Exception {
        // 模拟引擎返回带 18 位尾零的资产与盘口数据
        when(engineClient.assets(anyLong())).thenAnswer(inv -> List.of(
                new ApiController.AssetView(AssetType.USD,
                        new BigDecimal("60000.000000000000000000"), BigDecimal.ZERO),
                new ApiController.AssetView(AssetType.BTC,
                        new BigDecimal("1.000000000000000000"), BigDecimal.ZERO)));
        ApiController.OrderView paddedOrder = orderView(7, 2,
                new BigDecimal("60000.000000000000000000"),
                new BigDecimal("1.000000000000000000"));
        when(engineClient.orders(anyLong())).thenReturn(List.of(paddedOrder));
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of(paddedOrder)));
        // quotation 写入的快照已经去过尾零
        publishSnapshot("60000",
                "[{\"startTime\":1700000000000,\"open\":\"60000\",\"high\":\"60000\","
                        + "\"low\":\"60000\",\"close\":\"60000\",\"volume\":\"1\",\"tradeCount\":1}]");
        marketHandler.afterConnectionEstablished(marketSession);

        postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"BTC\",\"amount\":1.000000000000000000}", 200);

        // 资产、订单、盘口、K 线、最新价统一去尾零
        for (String url : new String[]{"/api/assets", "/api/orders", "/api/orderbook",
                "/api/klines?interval=MINUTE", "/api/ticker"}) {
            String body = mockMvc.perform(get(url).header("Authorization", bearer(bobToken)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertFalse(body.contains("000000000000000000"), url + " -> " + body);
            assertFalse(body.contains("6E+4"), url + " -> " + body);
        }
        assertEquals("60000", MAPPER.readTree(
                mockMvc.perform(get("/api/ticker")).andReturn().getResponse().getContentAsString())
                .get("lastPrice").asText());

        // WebSocket 连接建立时推送的 Redis 快照同样不带尾零
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(marketSession, times(1)).sendMessage(captor.capture());
        String snapshot = captor.getValue().getPayload();
        assertTrue(snapshot.contains("\"lastPrice\":\"60000\""), snapshot);
        assertFalse(snapshot.contains("000000000000000000"), snapshot);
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

    /** 下单和撤单各广播一次 Redis 最新快照；充值和参数校验失败不广播。 */
    @Test
    void createAndCancelOrderShouldBroadcastMarketSnapshot() throws Exception {
        publishSnapshot("60000",
                "[{\"startTime\":1700000000000,\"open\":\"60000\",\"high\":\"60000\","
                        + "\"low\":\"60000\",\"close\":\"60000\",\"volume\":\"1\",\"tradeCount\":1}]");
        // 连接建立时推一份当前快照
        marketHandler.afterConnectionEstablished(marketSession);
        verify(marketSession, times(1)).sendMessage(any(TextMessage.class));

        // 充值不改变盘口和行情，不广播
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        verify(marketSession, times(1)).sendMessage(any(TextMessage.class));

        // 下单后广播一次
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        verify(marketSession, times(2)).sendMessage(any(TextMessage.class));

        // 撤单后再广播一次
        postJson("/api/orders/42/cancel", aliceToken, null, 200);
        verify(marketSession, times(3)).sendMessage(any(TextMessage.class));
    }
}
