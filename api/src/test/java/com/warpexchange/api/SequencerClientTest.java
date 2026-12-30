package com.warpexchange.api;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// HTTP 方法与媒体类型、Spring 测试用 REST 服务器
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

// 金额类型
import java.math.BigDecimal;
// Map 接口：定序受理结果
import java.util.Map;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;
// MockRestServiceServer：校验请求路径、方法与请求体并用固定 JSON 模拟定序响应
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 定序客户端测试：验证三个 POST 路径、请求体字段与受理结果的 Map 反序列化。
 */
class SequencerClientTest {

    /** 模拟 HTTP 服务器：不依赖真实定序进程。 */
    private MockRestServiceServer server;
    /** 被测客户端。 */
    private SequencerClient sequencerClient;

    /** 每个测试前重建替身客户端与模拟服务器。 */
    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8085");
        // 把模拟服务器绑定到 RestClient 构建器
        server = MockRestServiceServer.bindTo(builder).build();
        // 用同一构建器创建被测客户端
        sequencerClient = new SequencerClient(builder.build());
    }

    /** 充值接口：POST 到 /internal/sequence/deposit，请求体带 userId、资产类型与金额。 */
    @Test
    void depositShouldPostUserIdAssetTypeAndAmount() {
        server.expect(requestTo("http://localhost:8085/internal/sequence/deposit"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json(
                        "{\"userId\":2,\"assetType\":\"USD\",\"amount\":10000}", true))
                .andRespond(withSuccess(
                        "{\"accepted\":true,\"sequenceId\":39}", MediaType.APPLICATION_JSON));

        // 调用充值接口
        Map<String, Object> result = sequencerClient.deposit(
                2L, AssetType.USD, new BigDecimal("10000"));

        // 校验请求已按预期发出
        server.verify();
        // 断言受理标记为 true
        assertEquals(Boolean.TRUE, result.get("accepted"));
        assertEquals(39, ((Number) result.get("sequenceId")).longValue());
    }

    /** 下单接口：POST 到 /internal/sequence/orders，返回 accepted、sequenceId 与 orderId。 */
    @Test
    void createOrderShouldPostDirectionPriceAndQuantity() {
        server.expect(requestTo("http://localhost:8085/internal/sequence/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json(
                        "{\"userId\":2,\"direction\":\"BUY\",\"price\":59000,\"quantity\":1}",
                        true))
                .andRespond(withSuccess(
                        "{\"accepted\":true,\"sequenceId\":40,\"orderId\":40}",
                        MediaType.APPLICATION_JSON));

        // 调用下单接口
        Map<String, Object> result = sequencerClient.createOrder(
                2L, Direction.BUY, new BigDecimal("59000"), new BigDecimal("1"));

        // 校验请求已按预期发出
        server.verify();
        // 断言受理标记为 true
        assertEquals(Boolean.TRUE, result.get("accepted"));
        assertEquals(40, ((Number) result.get("sequenceId")).longValue());
        assertEquals(40, ((Number) result.get("orderId")).longValue());
    }

    /** 撤单接口：POST 到 /internal/sequence/cancel，请求体带 userId 与 orderId。 */
    @Test
    void cancelShouldPostUserIdAndOrderId() {
        server.expect(requestTo("http://localhost:8085/internal/sequence/cancel"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"userId\":2,\"orderId\":42}", true))
                .andRespond(withSuccess(
                        "{\"accepted\":true,\"sequenceId\":41,\"orderId\":42}",
                        MediaType.APPLICATION_JSON));

        // 调用撤单接口
        Map<String, Object> result = sequencerClient.cancel(2L, 42L);

        // 校验请求已按预期发出
        server.verify();
        // 断言受理标记为 true
        assertEquals(Boolean.TRUE, result.get("accepted"));
        assertEquals(41, ((Number) result.get("sequenceId")).longValue());
        assertEquals(42, ((Number) result.get("orderId")).longValue());
    }
}
