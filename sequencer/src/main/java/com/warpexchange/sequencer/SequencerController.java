package com.warpexchange.sequencer;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 事件类型枚举与定序事件格式
import com.warpexchange.common.event.EventType;
import com.warpexchange.common.event.SequencedEvent;
// Spring Web 注解：接收 API 转发的写请求
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 金额类型
import java.math.BigDecimal;
// Map 接口：返回受理结果
import java.util.Map;

/**
 * 定序接口：供 API 转发写请求。
 *
 * <p>流水线顺序铁律：发号 → 落库 → 发 Kafka。
 * 落库在投递前，投递失败事件还在库里可补发；
 * 反过来下游有、库里没有，重放就缺账。
 * 本接口无鉴权，仅供内网调用，用户身份由 API 校验。
 */
@RestController
@RequestMapping("/internal/sequence")
public class SequencerController {

    /** 定序器：给请求发全局递增序号。 */
    private final Sequencer sequencer;
    /** 事件存储：定序事件落 MySQL。 */
    private final EventStore eventStore;
    /** 事件生产者：事件落库后同步发往 Kafka。 */
    private final EventProducer eventProducer;

    /**
     * 创建定序接口控制器。
     *
     * @param sequencer     定序器
     * @param eventStore    事件存储
     * @param eventProducer 事件生产者
     */
    public SequencerController(Sequencer sequencer, EventStore eventStore,
                               EventProducer eventProducer) {
        this.sequencer = sequencer;
        // 注入事件存储
        this.eventStore = eventStore;
        // 注入事件生产者
        this.eventProducer = eventProducer;
    }

    /**
     * 充值定序请求体。
     *
     * @param userId    充值用户 ID
     * @param assetType 资产类型
     * @param amount    充值金额
     */
    public record DepositRequest(long userId, AssetType assetType, BigDecimal amount) {
    }

    /**
     * 下单定序请求体。
     *
     * @param userId    下单用户 ID
     * @param direction 买卖方向
     * @param price     限价价格
     * @param quantity  下单数量
     */
    public record CreateOrderRequest(long userId, Direction direction,
                                     BigDecimal price, BigDecimal quantity) {
    }

    /**
     * 撤单定序请求体。
     *
     * @param userId  撤单用户 ID
     * @param orderId 要撤的订单 ID
     */
    public record CancelOrderRequest(long userId, long orderId) {
    }

    /**
     * 充值：发号 → 落库 → 发 Kafka，返回受理结果。
     *
     * @param request 充值请求体
     * @return 受理标记与事件序号
     */
    @PostMapping("/deposit")
    public Map<String, Object> deposit(@RequestBody DepositRequest request) {
        return publish(sequencer.sequenceDeposit(
                request.userId(), request.assetType(), request.amount()));
    }

    /**
     * 下单：发号 → 落库 → 发 Kafka，返回受理结果。
     *
     * @param request 下单请求体
     * @return 受理标记、事件序号与订单号
     */
    @PostMapping("/orders")
    public Map<String, Object> createOrder(@RequestBody CreateOrderRequest request) {
        return publish(sequencer.sequenceCreateOrder(
                request.userId(), request.direction(), request.price(), request.quantity()));
    }

    /**
     * 撤单：发号 → 落库 → 发 Kafka，返回受理结果。
     *
     * @param request 撤单请求体
     * @return 受理标记、事件序号与订单号
     */
    @PostMapping("/cancel")
    public Map<String, Object> cancel(@RequestBody CancelOrderRequest request) {
        return publish(sequencer.sequenceCancelOrder(request.userId(), request.orderId()));
    }

    /**
     * 落库、投递、返回受理结果。
     *
     * @param event 已发号的事件
     * @return 充值只返回 sequenceId；下单、撤单额外带 orderId
     */
    private Map<String, Object> publish(SequencedEvent event) {
        eventStore.save(event);
        // 同步发往 Kafka，失败直接抛异常
        eventProducer.send(event);
        // 充值只回序号，下单/撤单额外带订单号
        return event.type() == EventType.DEPOSIT
                ? Map.of("accepted", true, "sequenceId", event.sequenceId())
                : Map.of("accepted", true, "sequenceId", event.sequenceId(),
                        "orderId", event.orderId());
    }
}
