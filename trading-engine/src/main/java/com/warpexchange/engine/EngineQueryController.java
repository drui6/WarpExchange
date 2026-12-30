package com.warpexchange.engine;

// 订单实体：内部查询时转成视图
import com.warpexchange.common.OrderEntity;
// Spring Web 注解与 HTTP 映射类型
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 金额类型：金额转字符串避免 JSON 浮点精度问题
import java.math.BigDecimal;
// 集合接口：订单与盘口列表
import java.util.List;
// Map 接口：简单 JSON 响应
import java.util.Map;

/**
 * 引擎查询接口：供 API 系统读取资产、订单与盘口。
 *
 * <p>只读不写：写操作一律走 Kafka 事件，保证顺序；
 * 查询直接读内存状态，最新且快。
 * 本接口无鉴权，仅供内网服务间调用，
 * 用户身份由 API 校验后才转发到这里。
 */
@RestController
@RequestMapping("/internal")
public class EngineQueryController {

    /** 引擎状态：持有已完成重放与实时消费的 TradingEngine 实例。 */
    private final EngineState engineState;

    /**
     * 创建引擎查询控制器。
     *
     * @param engineState 引擎状态
     */
    public EngineQueryController(EngineState engineState) {
        this.engineState = engineState;
    }

    /**
     * 资产视图：金额转字符串避免 JSON 浮点精度问题，
     * 字段名 type 与 API 现有 AssetView 对齐，页面无需改动。
     *
     * @param type      资产类型名（USD / BTC）
     * @param available 可用余额
     * @param frozen    冻结余额
     */
    public record AssetView(String type, String available, String frozen) {
    }

    /**
     * 订单视图：金额与数量均转字符串，去掉尾零。
     *
     * @param orderId          订单 ID
     * @param userId           下单用户 ID
     * @param direction        买卖方向名
     * @param price            限价价格
     * @param quantity         下单总数量
     * @param unfilledQuantity 剩余未成交数量
     * @param status           订单状态名
     * @param createdAt        创建时间（毫秒时间戳）
     */
    public record OrderView(long orderId, long userId, String direction,
                            String price, String quantity, String unfilledQuantity,
                            String status, long createdAt) {
        /** 由订单实体转成视图。 */
        static OrderView of(OrderEntity order) {
            return new OrderView(order.getOrderId(), order.getUserId(),
                    order.getDirection().name(), fmt(order.getPrice()),
                    fmt(order.getQuantity()), fmt(order.getUnfilledQuantity()),
                    order.getStatus().name(), order.getCreatedAt());
        }
    }

    /**
     * 金额格式化：去掉尾零，60000.000... 显示为 60000。
     *
     * @param value 金额，可为 null
     * @return 去尾零后的纯十进制字符串，null 返回 null
     */
    private static String fmt(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 健康与进度：最后处理序号、对账结果。
     *
     * @return 引擎处理进度与总分账检查结果
     */
    @GetMapping("/status")
    public Map<String, Object> status() {
        TradingEngine engine = engineState.engine();
        // 返回最后处理序号与对账结果
        return Map.of(
                "lastProcessedSequenceId", engine.getLastProcessedSequenceId(),
                "totalZero", engine.checkTotalZero());
    }

    /**
     * 查某用户资产。
     *
     * @param userId 用户 ID
     * @return 该用户的资产视图列表（USD、BTC 各一份）
     */
    @GetMapping("/assets/{userId}")
    public List<AssetView> assets(@PathVariable long userId) {
        return engineState.engine().getAssets(userId).values().stream()
                .map(asset -> new AssetView(asset.getType().name(),
                        fmt(asset.getAvailable()), fmt(asset.getFrozen())))
                .toList();
    }

    /**
     * 查某用户活动订单。
     *
     * @param userId 用户 ID
     * @return 该用户的活动订单视图列表
     */
    @GetMapping("/orders/{userId}")
    public List<OrderView> orders(@PathVariable long userId) {
        return engineState.engine().getOrders(userId).stream()
                .map(OrderView::of).toList();
    }

    /**
     * 查某用户全部订单，含历史。
     *
     * @param userId 用户 ID
     * @return 该用户全部订单视图列表，按创建时间倒序
     */
    @GetMapping("/orders/{userId}/history")
    public List<OrderView> orderHistory(@PathVariable long userId) {
        return engineState.engine().getAllOrders(userId).stream()
                .map(OrderView::of).toList();
    }

    /**
     * 查盘口：买盘降序、卖盘升序。
     *
     * @return 买盘与卖盘订单视图列表
     */
    @GetMapping("/orderbook")
    public Map<String, List<OrderView>> orderBook() {
        TradingEngine engine = engineState.engine();
        // 买盘卖盘都转成视图返回
        return Map.of(
                "buyOrders", engine.getBuyBook().stream().map(OrderView::of).toList(),
                "sellOrders", engine.getSellBook().stream().map(OrderView::of).toList());
    }
}
