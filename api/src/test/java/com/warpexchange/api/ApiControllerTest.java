package com.warpexchange.api;

// JSON 解析工具：把响应体读成树
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// HTTP 媒体类型与 MockMvc 测试工具
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
// Redis 字符串模板：测试替身类型
import org.springframework.data.redis.core.StringRedisTemplate;

// 金额类型、动态列表、Map 与内存 Redis 存储
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// 断言：相等 / 为假 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟定序客户端与引擎客户端并验证调用次数与参数
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
// MockMvc 请求构造与结果断言
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 接口层测试：用 MockMvc 走完整 HTTP 流程（注册登录 → 写请求校验后转交定序进程 → 查引擎 → 读 Redis 行情快照）。
 * API 进程内无交易引擎、无定序器、无事件表、无行情计算、无 WebSocket 推送，
 * 定序由 SequencerClient 替身模拟，引擎查询由 EngineClient 替身模拟，行情接口读 Redis 快照替身。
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
    /** 定序客户端替身：模拟独立定序进程的受理响应，验证转发参数。 */
    private SequencerClient sequencerClient;
    /** 引擎查询客户端替身：模拟独立引擎的资产、订单、盘口查询。 */
    private EngineClient engineClient;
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
        // 用内存 Map 构造 Redis 替身
        redisTemplate = TestRedis.newTemplate(redisStore);
        // 用 H2 与 Redis 替身构造用户服务
        userService = new UserService(jdbcTemplate, redisTemplate);
        // 定序客户端用 Mockito 替身
        sequencerClient = mock(SequencerClient.class);
        // 充值受理返回固定结果
        when(sequencerClient.deposit(anyLong(), any(), any()))
                .thenReturn(Map.of("accepted", true, "sequenceId", 1L));
        // 下单受理返回固定结果与订单号
        when(sequencerClient.createOrder(anyLong(), any(), any(), any()))
                .thenReturn(Map.of("accepted", true, "sequenceId", 2L, "orderId", 2L));
        // 撤单受理返回固定结果
        when(sequencerClient.cancel(anyLong(), anyLong()))
                .thenAnswer(inv -> Map.of("accepted", true, "sequenceId", 3L,
                        "orderId", inv.getArgument(1)));
        // 引擎查询客户端用 Mockito 替身
        engineClient = mock(EngineClient.class);
        // alice 的活动订单列表，供撤单校验使用
        aliceOrders = new ArrayList<>();
        // bob 的活动订单列表
        bobOrders = new ArrayList<>();
        // 资产查询返回固定的 USD/BTC 两份资产
        when(engineClient.assets(anyLong())).thenAnswer(inv -> List.of(
                new ApiController.AssetView(AssetType.USD,
                        new BigDecimal("10000"), BigDecimal.ZERO),
                new ApiController.AssetView(AssetType.BTC,
                        BigDecimal.ZERO, BigDecimal.ZERO)));
        // 按用户返回各自的活动订单列表
        when(engineClient.orders(anyLong())).thenAnswer(inv -> {
            long userId = inv.getArgument(0);
            if (userId == 2) {
                return aliceOrders;
            }
            return userId == 3 ? bobOrders : List.of();
        });
        // 历史订单默认返回空列表
        when(engineClient.orderHistory(anyLong())).thenReturn(List.of());
        // 盘口默认返回空买卖盘
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of()));
        // 构建独立 MockMvc，只挂被测控制器
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ApiController(userService, sequencerClient,
                        engineClient, redisTemplate))
                .build();
        // 注册 alice 测试账号
        userService.register("alice@example.com", "secret123");
        // 注册 bob 测试账号
        userService.register("bob@example.com", "secret123");
        // 登录 alice 拿 token
        aliceToken = userService.login("alice@example.com", "secret123").token();
        // 登录 bob 拿 token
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
        // 有请求体就设置 JSON 内容类型与请求体
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        // 有 token 就带上 Authorization 头
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        // 执行请求并断言状态码
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        // 取响应体文本
        String responseBody = result.getResponse().getContentAsString();
        // 空响应返回 null 节点，否则解析成 JSON 树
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
        // 有 token 就带上 Authorization 头
        if (token != null) {
            builder.header("Authorization", bearer(token));
        }
        // 执行请求并断言状态码
        MvcResult result = mockMvc.perform(builder)
                .andExpect(status().is(expectedStatus))
                .andReturn();
        // 解析响应体成 JSON 树
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    /**
     * 往 Redis 替身里写一份行情快照，模拟 quotation 进程发布的结果。
     *
     * @param lastPrice    最新成交价
     * @param minuteKLines MINUTE 周期 K 线 JSON 数组
     */
    private void publishSnapshot(String lastPrice, String minuteKLines) {
        redisStore.put(ApiController.SNAPSHOT_KEY,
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
        // 断言返回的邮箱是规范化后的值
        assertEquals("carol@example.com", registered.get("email").asText());
        assertTrue(registered.get("userId").asLong() >= 2);

        // 用刚注册的账号登录
        JsonNode login = postJson("/api/login", null,
                "{\"email\":\"carol@example.com\",\"password\":\"secret123\"}", 200);
        // 断言返回非空 token
        assertFalse(login.get("token").asText().isBlank());
        assertEquals(registered.get("userId").asLong(), login.get("userId").asLong());

        // 重复注册、密码错误都返回 400
        postJson("/api/register", null,
                "{\"email\":\"carol@example.com\",\"password\":\"secret123\"}", 400);
        // 重复注册同一邮箱应返回 400
        postJson("/api/login", null,
                "{\"email\":\"carol@example.com\",\"password\":\"wrong-pass\"}", 400);
    }

    /** 受保护接口缺少或携带无效 token 时返回 401，盘口接口公开可访问。 */
    @Test
    void protectedEndpointsShouldRejectMissingOrInvalidToken() throws Exception {
        getJson("/api/assets", null, 401);
        // 无 token 访问资产返回 401
        getJson("/api/assets", "bad-token", 401);
        // 无 token 访问活动订单返回 401
        getJson("/api/orders", null, 401);
        // 无 token 访问历史订单返回 401
        getJson("/api/orders/history", null, 401);
        // 无 token 充值返回 401
        postJson("/api/deposit", null,
                "{\"assetType\":\"USD\",\"amount\":1000}", 401);
        // 无 token 下单返回 401
        postJson("/api/orders/1/cancel", null, null, 401);
        // 盘口是公开接口，不带 token 也能看
        getJson("/api/orderbook", null, 200);
    }

    /** 充值异步受理：转发给定序客户端并返回受理结果，非法参数不进定序进程。 */
    @Test
    void depositShouldAcceptEventAndRejectNonPositiveAmountBeforeSequencer() throws Exception {
        JsonNode accepted = postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"USD\",\"amount\":10000}", 200);
        // 断言充值受理成功
        assertTrue(accepted.get("accepted").asBoolean());
        assertEquals(1, accepted.get("sequenceId").asLong());
        // 断言按当前用户 ID 转发给定序客户端
        verify(sequencerClient).deposit(2L, AssetType.USD, new BigDecimal("10000"));

        // 资产类型缺失返回 400
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":0}", 400);
        // 金额为 0 返回 400
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\",\"amount\":-5}", 400);
        // 金额为负数返回 400
        postJson("/api/deposit", aliceToken, "{\"assetType\":\"USD\"}", 400);
        // 金额缺失返回 400
        postJson("/api/deposit", aliceToken, "{\"amount\":100}", 400);
        // 非法请求被参数校验拦住，只有第一次合法充值转发了定序进程
        verify(sequencerClient, times(1)).deposit(anyLong(), any(), any());

        // 资产查询转发给引擎客户端，且带上鉴权后的 userId
        JsonNode assets = getJson("/api/assets", aliceToken, 200);
        // 断言返回 USD、BTC 两份资产
        assertEquals(2, assets.size());
        assertEquals("USD", assets.get(0).get("type").asText());
        // 断言按当前用户 ID 查询资产
        verify(engineClient).assets(2);
    }

    /** 下单参数校验：价格非正、数量非正、缺方向或缺价格都返回 400 且不调用定序进程。 */
    @Test
    void createOrderShouldValidateFieldsBeforeSequencer() throws Exception {
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":0,\"quantity\":1}", 400);
        // 方向缺失返回 400
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":100,\"quantity\":-1}", 400);
        // 价格为 0 返回 400
        postJson("/api/orders", aliceToken,
                "{\"price\":100,\"quantity\":1}", 400);
        // 数量为负数返回 400
        postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"quantity\":1}", 400);

        // 断言非法请求没有转发给定序客户端
        verify(sequencerClient, never()).createOrder(anyLong(), any(), any(), any());
    }

    /** 三个写接口校验通过后都把请求整单转交定序客户端，并原样返回受理结果。 */
    @Test
    void writeEndpointsShouldForwardRequestsToSequencerProcess() throws Exception {
        // 引擎里先有一笔属于 alice 的活动订单，撤单才会返回 cancelled=true
        aliceOrders.add(orderView(42, 2, new BigDecimal("59000"), new BigDecimal("1")));
        JsonNode deposit = postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"USD\",\"amount\":60000}", 200);
        // 正常下单应受理
        JsonNode created = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}", 200);
        // 撤单应受理
        JsonNode cancelled = postJson("/api/orders/42/cancel", aliceToken, null, 200);

        // 断言返回的订单号正确
        assertEquals(1, deposit.get("sequenceId").asLong());
        assertTrue(deposit.get("accepted").asBoolean());
        assertEquals(2, created.get("sequenceId").asLong());
        assertEquals(2, created.get("orderId").asLong());
        assertEquals(3, cancelled.get("sequenceId").asLong());
        assertEquals(42, cancelled.get("orderId").asLong());
        assertTrue(cancelled.get("cancelled").asBoolean());

        // 转发参数带着鉴权后的 userId 与页面传入的业务字段
        verify(sequencerClient).deposit(2L, AssetType.USD, new BigDecimal("60000"));
        // 断言下单参数原样转发给定序客户端
        verify(sequencerClient).createOrder(2L, Direction.BUY,
                new BigDecimal("59000"), new BigDecimal("1"));
        // 断言撤单参数原样转发给定序客户端
        verify(sequencerClient).cancel(2L, 42L);
    }

    /** 撤单受理前先向引擎查自己的活动订单，别人的单和不存在的单都返回 cancelled=false。 */
    @Test
    void cancelOrderShouldCheckOwnActiveOrdersViaEngineClient() throws Exception {
        aliceOrders.add(orderView(42, 2, new BigDecimal("59000"), new BigDecimal("1")));

        // alice 撤自己的活动订单
        JsonNode own = postJson("/api/orders/42/cancel", aliceToken, null, 200);
        // 断言 cancelled 为 true
        assertTrue(own.get("cancelled").asBoolean());
        // 断言先按当前用户查了活动订单
        verify(engineClient).orders(2);

        // bob 尝试撤 alice 的订单
        JsonNode other = postJson("/api/orders/42/cancel", bobToken, null, 200);
        // 断言 cancelled 为 false
        assertFalse(other.get("cancelled").asBoolean());
        // 断言按 bob 的用户 ID 查询活动订单
        verify(engineClient).orders(3);

        // alice 撤一笔不存在的订单
        JsonNode missing = postJson("/api/orders/9999/cancel", aliceToken, null, 200);
        // 断言 cancelled 为 false
        assertFalse(missing.get("cancelled").asBoolean());

        // 三次撤单请求都转发了定序进程，cancelled 只是给页面的提示字段
        verify(sequencerClient, times(3)).cancel(anyLong(), anyLong());
        // 撤单事件仍会转发，由引擎判定是否有效
        verify(sequencerClient).cancel(eq(2L), eq(9999L));
    }

    /** 查询接口直接转发引擎客户端：订单只返回引擎给出的当前用户列表，盘口公开。 */
    @Test
    void queryEndpointsShouldDelegateToEngineClient() throws Exception {
        aliceOrders.add(orderView(42, 2, new BigDecimal("59000"), new BigDecimal("1")));
        // 构造一笔别人的卖单作为盘口数据
        ApiController.OrderView bookOrder = orderView(43, 3,
                new BigDecimal("60000"), new BigDecimal("0.5"));
        // 盘口替身返回该卖单
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of(bookOrder)));

        // 查询 alice 的活动订单
        JsonNode aliceOrdersJson = getJson("/api/orders", aliceToken, 200);
        // 断言只返回自己的订单
        assertEquals(1, aliceOrdersJson.size());
        assertEquals("BUY", aliceOrdersJson.get(0).get("direction").asText());
        assertEquals(0, getJson("/api/orders", bobToken, 200).size());
        // 匿名查询盘口
        JsonNode book = getJson("/api/orderbook", null, 200);
        // 断言盘口卖盘为空，不受用户订单影响
        assertEquals(0, book.get("buyOrders").size());
        assertEquals(1, book.get("sellOrders").size());
        assertEquals(0, new BigDecimal("60000").compareTo(
                book.get("sellOrders").get(0).get("price").decimalValue()));
    }

    /** 历史订单接口：按当前登录用户转发引擎，保留状态字段，与活动订单路径不冲突。 */
    @Test
    void orderHistoryShouldDelegateToEngineClientWithCurrentUser() throws Exception {
        when(engineClient.orderHistory(2)).thenReturn(List.of(
                new ApiController.OrderView(42, 2, Direction.BUY,
                        new BigDecimal("59000"), new BigDecimal("1"),
                        new BigDecimal("0"), "FULLY_FILLED", 2000L)));

        // 查询 alice 的历史订单
        JsonNode history = getJson("/api/orders/history", aliceToken, 200);
        // 断言返回全部订单
        assertEquals(1, history.size());
        assertEquals(42, history.get(0).get("orderId").asLong());
        assertEquals("FULLY_FILLED", history.get(0).get("status").asText());
        assertEquals(0, new BigDecimal("59000").compareTo(
                history.get(0).get("price").decimalValue()));
        // 断言按当前用户 ID 查询历史订单
        verify(engineClient).orderHistory(2);

        // bob 查历史走自己的 userId，不会看到 alice 的订单
        assertEquals(0, getJson("/api/orders/history", bobToken, 200).size());
        // 断言按 bob 的用户 ID 查询历史订单
        verify(engineClient).orderHistory(3);

        // 活动订单接口仍走 /api/orders，不受历史路径影响
        assertEquals(0, getJson("/api/orders", aliceToken, 200).size());
    }

    /** Redis 里还没有快照时：ticker 最新价为空字符串，K 线为空数组，非法周期也返回空数组而非 400。 */
    @Test
    void tickerAndKLinesShouldBeEmptyWithoutSnapshot() throws Exception {
        JsonNode ticker = getJson("/api/ticker", null, 200);
        // 断言最新价字段正确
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

        // 断言默认周期返回 K 线数组
        assertEquals("61000", getJson("/api/ticker", null, 200).get("lastPrice").asText());
        // 查询 MINUTE 周期 K 线
        JsonNode kLines = getJson("/api/klines?interval=MINUTE", null, 200);
        // 断言返回一根 K 线
        assertEquals(1, kLines.size());
        // 取第一根 K 线校验字段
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
        // 订单替身返回带数据库尾零的订单
        when(engineClient.orders(anyLong())).thenReturn(List.of(paddedOrder));
        // 盘口替身返回带数据库尾零的订单
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of(paddedOrder)));
        // quotation 写入的快照已经去过尾零
        publishSnapshot("60000",
                "[{\"startTime\":1700000000000,\"open\":\"60000\",\"high\":\"60000\","
                        + "\"low\":\"60000\",\"close\":\"60000\",\"volume\":\"1\",\"tradeCount\":1}]");

        // 下单请求带尾零金额
        postJson("/api/deposit", aliceToken,
                "{\"assetType\":\"BTC\",\"amount\":1.000000000000000000}", 200);

        // 资产、订单、盘口、K 线、最新价统一去尾零
        for (String url : new String[]{"/api/assets", "/api/orders", "/api/orderbook",
                "/api/klines?interval=MINUTE", "/api/ticker"}) {
            String body = mockMvc.perform(get(url).header("Authorization", bearer(bobToken)))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            // 断言响应体不含数据库读回的尾零
            assertFalse(body.contains("000000000000000000"), url + " -> " + body);
            assertFalse(body.contains("6E+4"), url + " -> " + body);
        }
        // 断言数值字段是去尾零后的纯数字
        assertEquals("60000", MAPPER.readTree(
                mockMvc.perform(get("/api/ticker")).andReturn().getResponse().getContentAsString())
                .get("lastPrice").asText());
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

        // 取原始响应体文本
        String body = result.getResponse().getContentAsString();
        // 断言原始 JSON 里没有多余的尾零
        assertFalse(body.contains("passwordHash"));
        assertFalse(body.contains("secret123"));
    }
}
