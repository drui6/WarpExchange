package com.warpexchange.api;

// 泛型响应类型：把 JSON 数组反序列化成指定 View 列表
import org.springframework.core.ParameterizedTypeReference;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;
// Spring 6 同步 HTTP 客户端：调用引擎内部查询接口
import org.springframework.web.client.RestClient;

// 列表接口：资产、订单、盘口订单列表
import java.util.List;

/**
 * 引擎查询客户端：API 向独立引擎进程读取资产、订单、盘口。
 *
 * <p>只读查询走 HTTP 同步调用，写操作走 Kafka 事件。
 * 引擎不可用时查询直接报错，不返回假数据，
 * 页面看到错误总比看到过期资产强。
 */
@Component
public class EngineClient {

    /** 引擎内部查询接口地址：独立进程默认监听 8082。 */
    private static final String ENGINE_BASE_URL = "http://localhost:8082";

    /** HTTP 客户端：复用连接池，线程安全。 */
    private final RestClient restClient;

    /** 创建客户端：默认连本机独立引擎进程。 */
    public EngineClient() {
        this(RestClient.create(ENGINE_BASE_URL));
    }

    /**
     * 创建客户端：允许测试注入替身 RestClient。
     *
     * @param restClient 已配置好 baseUrl 的 HTTP 客户端
     */
    EngineClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /**
     * 查某用户的资产视图列表。
     *
     * @param userId 用户 ID
     * @return 资产视图列表（引擎返回字符串金额，Jackson 可反序列化为 BigDecimal）
     */
    public List<ApiController.AssetView> assets(long userId) {
        return restClient.get()
                .uri("/internal/assets/{userId}", userId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    /**
     * 查某用户的活动订单视图列表。
     *
     * @param userId 用户 ID
     * @return 活动订单视图列表
     */
    public List<ApiController.OrderView> orders(long userId) {
        return restClient.get()
                .uri("/internal/orders/{userId}", userId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    /**
     * 查某用户全部订单（含历史）视图列表。
     *
     * @param userId 用户 ID
     * @return 历史订单视图列表，按创建时间倒序
     */
    public List<ApiController.OrderView> orderHistory(long userId) {
        return restClient.get()
                .uri("/internal/orders/{userId}/history", userId)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    /**
     * 查盘口：买盘降序、卖盘升序。
     *
     * @return 买盘与卖盘订单视图
     */
    public ApiController.OrderBookView orderBook() {
        return restClient.get()
                .uri("/internal/orderbook")
                .retrieve()
                .body(ApiController.OrderBookView.class);
    }
}
