package com.warpexchange.api;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 泛型响应类型：把 JSON 对象反序列化成 Map
import org.springframework.core.ParameterizedTypeReference;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;
// Spring 6 同步 HTTP 客户端：调用定序进程内部接口
import org.springframework.web.client.RestClient;

// 金额类型
import java.math.BigDecimal;
// Map 接口：定序受理结果（accepted / sequenceId / orderId）
import java.util.Map;

/**
 * 定序客户端：API 把写请求转发给独立定序进程（8085）发号、落库、投递 Kafka。
 *
 * <p>API 自身不再持有定序器、事件表与 Kafka 生产者，
 * 只负责鉴权与参数校验，校验通过后整单交给定序进程。
 */
@Component
public class SequencerClient {

    /** 定序进程接口地址：独立进程默认监听 8085。 */
    private static final String SEQUENCER_BASE_URL = "http://localhost:8085";

    /** HTTP 客户端：复用连接池，线程安全。 */
    private final RestClient restClient;

    /** 创建客户端：默认连本机独立定序进程。 */
    public SequencerClient() {
        this(RestClient.create(SEQUENCER_BASE_URL));
    }

    /**
     * 创建客户端：允许测试注入替身 RestClient。
     *
     * @param restClient 已配置好 baseUrl 的 HTTP 客户端
     */
    SequencerClient(RestClient restClient) {
        this.restClient = restClient;
    }

    /**
     * 充值定序请求体。
     *
     * @param userId    充值用户 ID
     * @param assetType 资产类型
     * @param amount    充值金额
     */
    record DepositRequest(long userId, AssetType assetType, BigDecimal amount) {
    }

    /**
     * 下单定序请求体。
     *
     * @param userId    下单用户 ID
     * @param direction 买卖方向
     * @param price     限价价格
     * @param quantity  下单数量
     */
    record CreateOrderRequest(long userId, Direction direction,
                              BigDecimal price, BigDecimal quantity) {
    }

    /**
     * 撤单定序请求体。
     *
     * @param userId  撤单用户 ID
     * @param orderId 要撤的订单 ID
     */
    record CancelOrderRequest(long userId, long orderId) {
    }

    /**
     * 转交充值请求给定序进程。
     *
     * @param userId    用户 ID
     * @param assetType 资产类型
     * @param amount    充值金额
     * @return 受理结果（accepted、sequenceId）
     */
    public Map<String, Object> deposit(long userId, AssetType assetType, BigDecimal amount) {
        return restClient.post()
                .uri("/internal/sequence/deposit")
                .body(new DepositRequest(userId, assetType, amount))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    /**
     * 转交下单请求给定序进程。
     *
     * @param userId    用户 ID
     * @param direction 买卖方向
     * @param price     限价价格
     * @param quantity  下单数量
     * @return 受理结果（accepted、sequenceId、orderId）
     */
    public Map<String, Object> createOrder(long userId, Direction direction,
                                           BigDecimal price, BigDecimal quantity) {
        return restClient.post()
                .uri("/internal/sequence/orders")
                .body(new CreateOrderRequest(userId, direction, price, quantity))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }

    /**
     * 转交撤单请求给定序进程。
     *
     * @param userId  用户 ID
     * @param orderId 要撤的订单 ID
     * @return 受理结果（accepted、sequenceId、orderId）
     */
    public Map<String, Object> cancel(long userId, long orderId) {
        return restClient.post()
                .uri("/internal/sequence/cancel")
                .body(new CancelOrderRequest(userId, orderId))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {
                });
    }
}
