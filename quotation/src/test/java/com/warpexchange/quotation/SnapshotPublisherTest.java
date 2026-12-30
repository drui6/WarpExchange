package com.warpexchange.quotation;

// JSON 解析工具：核对写进 Redis 的快照结构
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// Redis 字符串模板与值操作接口
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
// HTTP 媒体类型与 Spring 测试用 REST 服务器
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Mockito 参数捕获器
import org.mockito.ArgumentCaptor;

// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
// Mockito：模拟 Redis 模板并捕获写入内容
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
// MockRestServiceServer：模拟引擎盘口响应
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 快照发布器测试：验证快照 JSON 结构、金额去尾零、Redis 存储与频道通知。
 */
class SnapshotPublisherTest {

    /** 共享 JSON 解析器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 消费一笔成交后发布完整快照：最新价、盘口、四周期 K 线一致，且写 Redis 并通知频道。 */
    @Test
    void publishShouldWriteSnapshotToRedisAndNotifyChannel() throws Exception {
        QuotationService quotationService = new QuotationService();
        // 先喂一笔带 18 位尾零的成交
        quotationService.onTick(new QuotationService.Tick(
                new BigDecimal("60000.000000000000000000"),
                new BigDecimal("1.000000000000000000"),
                1_700_000_040_000L));

        // 构造指向引擎的 RestClient 构建器
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8082");
        // 绑定模拟服务器，不连真实引擎
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        // 模拟盘口接口返回一笔买单
        server.expect(requestTo("http://localhost:8082/internal/orderbook"))
                .andRespond(withSuccess("""
                        {"buyOrders":[{"orderId":2,"userId":2,"direction":"BUY","price":"50000",
                          "quantity":"0.5","unfilledQuantity":"0.5","status":"OPEN","createdAt":1001}],
                         "sellOrders":[]}
                        """, MediaType.APPLICATION_JSON));

        @SuppressWarnings("unchecked")
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(ops);

        SnapshotPublisher publisher = new SnapshotPublisher(
                quotationService, redisTemplate, builder.build());
        publisher.publish();

        server.verify();
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(ops).set(eq(SnapshotPublisher.SNAPSHOT_KEY), jsonCaptor.capture());
        verify(redisTemplate).convertAndSend(eq(SnapshotPublisher.CHANNEL),
                eq(jsonCaptor.getValue()));

        JsonNode snapshot = MAPPER.readTree(jsonCaptor.getValue());
        assertEquals("market", snapshot.get("type").asText());
        assertEquals("60000", snapshot.get("lastPrice").asText());
        assertEquals(1, snapshot.get("buyOrders").size());
        assertEquals(0, snapshot.get("sellOrders").size());
        assertEquals("50000", snapshot.get("buyOrders").get(0).get("price").asText());
        for (String interval : new String[]{"SECOND", "MINUTE", "HOUR", "DAY"}) {
            assertEquals(1, snapshot.get("klines").get(interval).size());
        }
        JsonNode minute = snapshot.get("klines").get("MINUTE").get(0);
        assertEquals("60000", minute.get("open").asText());
        assertEquals("1", minute.get("volume").asText());
        assertEquals(1, minute.get("tradeCount").asLong());
        // 最近成交：金额去尾零，时间戳为毫秒数
        JsonNode ticks = snapshot.get("ticks");
        assertEquals(1, ticks.size());
        assertEquals("60000", ticks.get(0).get("price").asText());
        assertEquals("1", ticks.get(0).get("quantity").asText());
        assertEquals(1_700_000_040_000L, ticks.get(0).get("createdAt").asLong());
        assertTrue(!jsonCaptor.getValue().contains("000000000000000000"));
    }
}
