package com.warpexchange.api;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// HTTP 媒体类型与 Spring 测试用 REST 服务器
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

// 金额类型
import java.math.BigDecimal;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;
// MockRestServiceServer：校验请求路径并用固定 JSON 模拟引擎响应
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 引擎查询客户端测试：验证三个 GET 路径以及引擎字符串金额、枚举字段的反序列化。
 */
class EngineClientTest {

    /** 模拟 HTTP 服务器：不依赖真实引擎进程。 */
    private MockRestServiceServer server;
    /** 被测客户端。 */
    private EngineClient engineClient;

    /** 每个测试前重建替身客户端与模拟服务器。 */
    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://localhost:8082");
        server = MockRestServiceServer.bindTo(builder).build();
        engineClient = new EngineClient(builder.build());
    }

    /** 资产接口：引擎的 type 与字符串金额能正确映射成 API 的 AssetView。 */
    @Test
    void assetsShouldDeserializeEngineTypeAndStringAmounts() {
        server.expect(requestTo("http://localhost:8082/internal/assets/2"))
                .andRespond(withSuccess("""
                        [{"type":"USD","available":"75000","frozen":"25000"},
                         {"type":"BTC","available":"0","frozen":"0"}]
                        """, MediaType.APPLICATION_JSON));

        var assets = engineClient.assets(2);

        server.verify();
        assertEquals(2, assets.size());
        assertEquals(AssetType.USD, assets.get(0).type());
        assertEquals(0, new BigDecimal("75000").compareTo(assets.get(0).available()));
        assertEquals(0, new BigDecimal("25000").compareTo(assets.get(0).frozen()));
    }

    /** 订单接口：引擎返回的字符串方向、价格、数量能映射成 API 的 OrderView。 */
    @Test
    void ordersShouldDeserializeEngineOrderViews() {
        server.expect(requestTo("http://localhost:8082/internal/orders/2"))
                .andRespond(withSuccess("""
                        [{"orderId":2,"userId":2,"direction":"BUY","price":"50000",
                          "quantity":"0.5","unfilledQuantity":"0.5","status":"OPEN",
                          "createdAt":1001}]
                        """, MediaType.APPLICATION_JSON));

        var orders = engineClient.orders(2);

        server.verify();
        assertEquals(1, orders.size());
        assertEquals(2, orders.get(0).orderId());
        assertEquals(Direction.BUY, orders.get(0).direction());
        assertEquals(0, new BigDecimal("50000").compareTo(orders.get(0).price()));
        assertEquals(0, new BigDecimal("0.5").compareTo(orders.get(0).quantity()));
    }

    /** 盘口接口：引擎 Map 的 buyOrders、sellOrders 能映射成 OrderBookView。 */
    @Test
    void orderBookShouldDeserializeBuyAndSellLists() {
        server.expect(requestTo("http://localhost:8082/internal/orderbook"))
                .andRespond(withSuccess("""
                        {"buyOrders":[{"orderId":2,"userId":2,"direction":"BUY","price":"50000",
                          "quantity":"0.5","unfilledQuantity":"0.5","status":"OPEN",
                          "createdAt":1001}],"sellOrders":[]}
                        """, MediaType.APPLICATION_JSON));

        ApiController.OrderBookView book = engineClient.orderBook();

        server.verify();
        assertEquals(1, book.buyOrders().size());
        assertEquals(0, book.sellOrders().size());
        assertEquals(0, new BigDecimal("50000").compareTo(book.buyOrders().get(0).price()));
    }
}
