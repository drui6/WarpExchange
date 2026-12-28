package com.warpexchange.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.warpexchange.engine.TradingEngine;
import com.warpexchange.sequencer.Sequencer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * API 接口层测试：用 MockMvc 走完整 HTTP 流程（注册登录 → 充值 → 下单 → 撤单 → 查资产盘口）。
 */
class ApiControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private UserService userService;
    private Sequencer sequencer;
    private TradingEngine engine;
    private MockMvc mockMvc;
    private String aliceToken;
    private String bobToken;

    @BeforeEach
    void setUp() {
        userService = new UserService();
        sequencer = new Sequencer();
        engine = new TradingEngine();
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ApiController(userService, sequencer, engine))
                .build();
        userService.register("alice@example.com", "secret123");
        userService.register("bob@example.com", "secret123");
        aliceToken = userService.login("alice@example.com", "secret123").token();
        bobToken = userService.login("bob@example.com", "secret123").token();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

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

    @Test
    void insufficientBalanceShouldReturnSuccessFalse() throws Exception {
        JsonNode result = postJson("/api/orders", aliceToken,
                "{\"direction\":\"BUY\",\"price\":60000,\"quantity\":1}", 200);

        assertFalse(result.get("success").asBoolean());
        assertTrue(result.get("order").isNull());
        assertEquals(0, result.get("matches").size());
        assertEquals(0, getJson("/api/orders", aliceToken, 200).size());
    }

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

    @Test
    void cancelMissingOrderShouldReturnCancelledFalse() throws Exception {
        JsonNode result = postJson("/api/orders/9999/cancel", aliceToken, null, 200);

        assertFalse(result.get("cancelled").asBoolean());
    }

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
}
