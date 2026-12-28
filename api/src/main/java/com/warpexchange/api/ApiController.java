package com.warpexchange.api;

// 公共模型：资产实体、资产类型、买卖方向、订单实体、订单状态
import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// 引擎侧返回类型：成交记录、引擎门面
import com.warpexchange.engine.MatchResult;
import com.warpexchange.engine.TradingEngine;
// 行情服务：K 线聚合结果和周期枚举
import com.warpexchange.quotation.KLine;
import com.warpexchange.quotation.KLineInterval;
import com.warpexchange.quotation.QuotationService;
// 定序器：给写请求发号
import com.warpexchange.sequencer.Sequencer;
// Spring Web 注解与 HTTP 响应类型
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// 金额类型
import java.math.BigDecimal;
// 列表接口
import java.util.List;
// Map 接口：简单 JSON 响应
import java.util.Map;

/**
 * API 接口层：注册登录、资产、充值、下单、撤单、盘口。
 *
 * <p>每道写请求走同一条流水线：验 token → 校验参数 →
 * 定序器发号 → 事件落库 → 同步发 Kafka → 引擎处理事件。
 * 参数校验是防毒事件的第一道墙：金额、价格、数量小于等于 0 的请求
 * 在这里就被拒，绝不进定序器，否则引擎抛异常会卡死整条事件链。
 *
 * <p>落库与发 Kafka 都在引擎处理之前：事件表是重启重放的账本源头，
 * Kafka 主题 sequenced-events 是下游消费的有序事件流；
 * 两者都确认后才更新内存状态，避免只改了账却丢了事件。
 *
 * <p>返回给客户端的是 DTO 记录，不是内部实体，
 * 内部字段怎么改都不影响接口，密码哈希等敏感字段也不会漏出去。
 */
@RestController
@RequestMapping("/api")
public class ApiController {

    /** 用户服务：注册登录和 token 校验。 */
    private final UserService userService;
    /** 定序器：给每个写请求发全局递增序号。 */
    private final Sequencer sequencer;
    /** 交易引擎：处理事件、查资产订单盘口。 */
    private final TradingEngine tradingEngine;
    /** 行情服务：接收成交 Tick 聚合 K 线，查最新价。 */
    private final QuotationService quotationService;
    /** 行情推送处理器：下单、撤单后广播最新快照给浏览器。 */
    private final MarketWebSocketHandler marketHandler;
    /** 事件存储：定序后、处理前把事件落库，作为重启重放的账本源头。 */
    private final EventStore eventStore;
    /** 事件生产者：事件落库后同步发往 Kafka，供下游消费。 */
    private final EventProducer eventProducer;

    /**
     * 创建接口控制器。
     *
     * @param userService      用户服务
     * @param sequencer        定序器
     * @param tradingEngine    交易引擎
     * @param quotationService 行情服务
     * @param marketHandler    行情推送处理器
     * @param eventStore       事件存储
     * @param eventProducer    事件生产者
     */
    public ApiController(UserService userService, Sequencer sequencer,
                         TradingEngine tradingEngine,
                         QuotationService quotationService,
                         MarketWebSocketHandler marketHandler,
                         EventStore eventStore,
                         EventProducer eventProducer) {
        this.userService = userService;
        this.sequencer = sequencer;
        this.tradingEngine = tradingEngine;
        this.quotationService = quotationService;
        this.marketHandler = marketHandler;
        this.eventStore = eventStore;
        this.eventProducer = eventProducer;
    }

    // ---------- 请求与响应 DTO ----------

    /**
     * 注册和登录请求体。
     *
     * @param email    邮箱
     * @param password 密码明文（只在请求里出现，服务端只存哈希）
     */
    public record AuthRequest(String email, String password) {
    }

    /**
     * 充值请求体。
     *
     * @param assetType 资产类型（USD / BTC）
     * @param amount    充值金额，必须大于 0
     */
    public record DepositRequest(AssetType assetType, BigDecimal amount) {
    }

    /**
     * 下单请求体。
     *
     * @param direction 买卖方向
     * @param price     限价价格，必须大于 0
     * @param quantity  下单数量，必须大于 0
     */
    public record CreateOrderRequest(Direction direction, BigDecimal price,
                                     BigDecimal quantity) {
    }

    /**
     * 资产视图：返回给客户端的资产快照。
     *
     * @param type      资产类型
     * @param available 可用余额
     * @param frozen    冻结余额
     */
    public record AssetView(AssetType type, BigDecimal available, BigDecimal frozen) {
        /** 由资产实体转成视图，不暴露内部实体的其他细节。 */
        static AssetView of(AssetEntity asset) {
            return new AssetView(asset.getType(),
                    num(asset.getAvailable()), num(asset.getFrozen()));
        }
    }

    /**
     * 订单视图：返回给客户端的订单快照。
     *
     * @param orderId           订单 ID
     * @param userId            下单用户 ID
     * @param direction         买卖方向
     * @param price             限价价格
     * @param quantity          下单总数量
     * @param unfilledQuantity  剩余未成交数量
     * @param status            订单状态名
     * @param createdAt         创建时间（毫秒时间戳）
     */
    public record OrderView(long orderId, long userId, Direction direction,
                            BigDecimal price, BigDecimal quantity,
                            BigDecimal unfilledQuantity, String status, long createdAt) {
        /** 由订单实体转成视图。 */
        static OrderView of(OrderEntity order) {
            return new OrderView(order.getOrderId(), order.getUserId(),
                    order.getDirection(), num(order.getPrice()), num(order.getQuantity()),
                    num(order.getUnfilledQuantity()), order.getStatus().name(),
                    order.getCreatedAt());
        }
    }

    /**
     * 成交视图：返回给客户端的一笔成交记录。
     *
     * @param takerOrderId 主动吃单的订单 ID
     * @param makerOrderId 被动挂单的订单 ID
     * @param price        成交价
     * @param quantity     成交数量
     */
    public record MatchView(long takerOrderId, long makerOrderId,
                            BigDecimal price, BigDecimal quantity) {
        /** 由撮合结果转成视图。 */
        static MatchView of(MatchResult match) {
            return new MatchView(match.takerOrder().getOrderId(),
                    match.makerOrder().getOrderId(),
                    num(match.price()), num(match.quantity()));
        }
    }

    /**
     * 下单响应：是否成功、订单快照和本次成交列表。
     *
     * @param success 下单是否成功（余额不足为 false）
     * @param order   创建的订单，失败时为 null
     * @param matches 本次成交列表，无成交为空列表
     */
    public record CreateOrderResponse(boolean success, OrderView order,
                                      List<MatchView> matches) {
    }

    /**
     * 盘口视图：买盘和卖盘排队订单。
     *
     * @param buyOrders  买盘订单（出价高、时间早的在前）
     * @param sellOrders 卖盘订单（要价低、时间早的在前）
     */
    public record OrderBookView(List<OrderView> buyOrders, List<OrderView> sellOrders) {
    }

    // ---------- 注册登录 ----------

    /**
     * 注册新用户。
     *
     * @param request 邮箱和密码
     * @return 新用户的 userId 和规范化后的邮箱
     */
    @PostMapping("/register")
    public Map<String, Object> register(@RequestBody AuthRequest request) {
        UserService.User user = userService.register(request.email(), request.password());
        return Map.of("userId", user.id(), "email", user.email());
    }

    /**
     * 登录：校验邮箱密码，成功返回 token。
     *
     * @param request 邮箱和密码
     * @return 登录凭证 token、userId 和邮箱
     */
    @PostMapping("/login")
    public UserService.LoginResult login(@RequestBody AuthRequest request) {
        return userService.login(request.email(), request.password());
    }

    // ---------- 资产与充值 ----------

    /**
     * 查询当前登录用户的全部资产（USD、BTC 各一份）。
     *
     * @param authorization 请求头 Authorization: Bearer token
     * @return 资产视图列表
     */
    @GetMapping("/assets")
    public List<AssetView> assets(@RequestHeader(value = "Authorization", required = false)
                                  String authorization) {
        long userId = requireUserId(authorization);
        return tradingEngine.getAssets(userId).values().stream()
                .map(AssetView::of).toList();
    }

    /**
     * 充值：校验参数 → 定序发号 → 引擎处理事件。
     *
     * @param authorization 请求头 Authorization: Bearer token
     * @param request       资产类型和金额
     * @return 充值后的资产视图列表
     */
    @PostMapping("/deposit")
    public List<AssetView> deposit(@RequestHeader(value = "Authorization", required = false)
                                   String authorization,
                                   @RequestBody DepositRequest request) {
        long userId = requireUserId(authorization);
        if (request.assetType() == null) {
            throw new IllegalArgumentException("assetType is required");
        }
        requirePositive(request.amount(), "amount");
        SequencedEvent event = sequencer.sequenceDeposit(
                userId, request.assetType(), request.amount());
        // 先落库再处理：事件表是账本源头，重启后靠它重放恢复
        eventStore.save(event);
        // 同步发 Kafka，确认后才继续处理，避免下游缺号
        eventProducer.send(event);
        tradingEngine.processEvent(event);
        return assets(authorization);
    }

    // ---------- 下单撤单 ----------

    /**
     * 下单：校验参数 → 定序发号 → 引擎处理事件（建单冻结、撮合、清算）。
     *
     * @param authorization 请求头 Authorization: Bearer token
     * @param request       买卖方向、价格、数量
     * @return 下单结果：是否成功、订单快照、成交列表
     */
    @PostMapping("/orders")
    public CreateOrderResponse createOrder(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody CreateOrderRequest request) {
        long userId = requireUserId(authorization);
        if (request.direction() == null) {
            throw new IllegalArgumentException("direction is required");
        }
        requirePositive(request.price(), "price");
        requirePositive(request.quantity(), "quantity");
        SequencedEvent event = sequencer.sequenceCreateOrder(
                userId, request.direction(), request.price(), request.quantity());
        // 先落库再处理：事件表是账本源头，重启后靠它重放恢复
        eventStore.save(event);
        // 同步发 Kafka，确认后才继续处理，避免下游缺号
        eventProducer.send(event);
        TradingEngine.ProcessResult result = tradingEngine.processEvent(event);
        // 成交喂行情系统攒 K 线，时间用事件时间保证重放一致
        for (MatchResult match : result.matches()) {
            quotationService.onTick(new QuotationService.Tick(
                    match.price(), match.quantity(), event.createdAt()));
        }
        TradingEngine.CreateOrderResult orderResult = result.orderResult();
        // 下单可能改变盘口和成交价，处理完立刻推给所有在线页面
        marketHandler.broadcast();
        return new CreateOrderResponse(orderResult.success(),
                orderResult.success() ? OrderView.of(orderResult.order()) : null,
                result.matches().stream().map(MatchView::of).toList());
    }

    /**
     * 撤单：只能撤自己的活动订单，成功则解冻剩余资产。
     *
     * @param authorization 请求头 Authorization: Bearer token
     * @param orderId       要撤的订单 ID
     * @return 订单 ID 和撤单是否成功
     */
    @PostMapping("/orders/{orderId}/cancel")
    public Map<String, Object> cancelOrder(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable long orderId) {
        long userId = requireUserId(authorization);
        // 先记住这个订单对象，撤单结果看它的最终状态。
        // 不能简单判断"订单是否已不在活动名单"：撤不存在或别人的订单时，
        // noneMatch 会因为根本没这个订单而误报成功。
        OrderEntity target = tradingEngine.getOrders(userId).stream()
                .filter(order -> order.getOrderId() == orderId)
                .findFirst().orElse(null);
        SequencedEvent event = sequencer.sequenceCancelOrder(userId, orderId);
        // 先落库再处理：事件表是账本源头，重启后靠它重放恢复
        eventStore.save(event);
        // 同步发 Kafka，确认后才继续处理，避免下游缺号
        eventProducer.send(event);
        tradingEngine.processEvent(event);
        boolean cancelled = target != null && target.getStatus() == OrderStatus.CANCELLED;
        // 撤单会改变盘口，处理完立刻推给所有在线页面
        marketHandler.broadcast();
        return Map.of("orderId", orderId, "cancelled", cancelled);
    }

    /**
     * 查询当前登录用户的活动订单。
     *
     * @param authorization 请求头 Authorization: Bearer token
     * @return 活动订单视图列表
     */
    @GetMapping("/orders")
    public List<OrderView> orders(@RequestHeader(value = "Authorization", required = false)
                                  String authorization) {
        long userId = requireUserId(authorization);
        return tradingEngine.getOrders(userId).stream().map(OrderView::of).toList();
    }

    // ---------- 盘口（公开） ----------

    /**
     * 查询盘口：公开接口，不需要登录。
     *
     * @return 买盘和卖盘订单列表
     */
    @GetMapping("/orderbook")
    public OrderBookView orderBook() {
        return new OrderBookView(
                tradingEngine.getBuyBook().stream().map(OrderView::of).toList(),
                tradingEngine.getSellBook().stream().map(OrderView::of).toList());
    }

    // ---------- 行情（公开） ----------

    /**
     * K 线视图：返回给客户端的一根 K 线。
     *
     * @param startTime  桶起始时间戳
     * @param open       开盘价
     * @param high       最高价
     * @param low        最低价
     * @param close      收盘价
     * @param volume     成交量
     * @param tradeCount 成交笔数
     */
    public record KLineView(long startTime, BigDecimal open, BigDecimal high,
                            BigDecimal low, BigDecimal close, BigDecimal volume,
                            long tradeCount) {
        /** 由行情服务的 K 线转成视图。 */
        static KLineView of(KLine kLine) {
            return new KLineView(kLine.getStartTime(), num(kLine.getOpen()),
                    num(kLine.getHigh()), num(kLine.getLow()), num(kLine.getClose()),
                    num(kLine.getVolume()), kLine.getTradeCount());
        }
    }

    /**
     * 查询 K 线：公开接口，按周期取最近 limit 根，按时间从旧到新。
     *
     * @param interval K 线周期，默认 MINUTE
     * @param limit    最多返回根数，默认 100，范围限制在 1~1000
     * @return K 线视图列表
     */
    @GetMapping("/klines")
    public List<KLineView> kLines(
            @RequestParam(defaultValue = "MINUTE") KLineInterval interval,
            @RequestParam(defaultValue = "100") int limit) {
        return quotationService.getKLines(interval, Math.min(Math.max(limit, 1), 1000))
                .stream().map(KLineView::of).toList();
    }

    /**
     * 查询最新行情：公开接口，返回交易对和最新成交价（没成交过时为空字符串）。
     *
     * @return 交易对与最新成交价
     */
    @GetMapping("/ticker")
    public Map<String, Object> ticker() {
        BigDecimal lastPrice = quotationService.getLastPrice();
        return Map.of("symbol", "BTC/USD",
                "lastPrice", lastPrice == null ? "" : fmt(lastPrice));
    }

    // ---------- 工具与异常 ----------

    /**
     * 金额格式化：去掉尾零，60000.000... 显示为 60000。
     *
     * @param value 金额，可为 null
     * @return 去尾零后的纯十进制字符串，null 返回 null
     */
    static String fmt(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    /**
     * 金额数值归一化：去掉 DECIMAL(36,18) 读回带来的尾零，
     * 同时保证 scale 不为负，避免 Jackson 将 60000 序列化成 6E+4。
     *
     * @param value 金额，可为 null
     * @return 去尾零后的 BigDecimal，null 返回 null
     */
    static BigDecimal num(BigDecimal value) {
        return value == null ? null : new BigDecimal(fmt(value));
    }

    /**
     * 从 Authorization: Bearer &lt;token&gt; 头解析 userId，无效抛 401。
     *
     * @param authorization 请求头原值，可为 null
     * @return 登录用户 ID
     * @throws UnauthorizedException 缺少 token 或 token 无效
     */
    private long requireUserId(String authorization) {
        String token = authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring("Bearer ".length()) : null;
        Long userId = userService.authenticate(token);
        if (userId == null) {
            throw new UnauthorizedException();
        }
        return userId;
    }

    /**
     * 金额类参数必须大于 0，非法请求不进定序器。
     *
     * @param value 待校验数值
     * @param field 字段名，用于错误信息
     * @throws IllegalArgumentException 数值为 null 或小于等于 0
     */
    private static void requirePositive(BigDecimal value, String field) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException(field + " must be greater than 0");
        }
    }

    /** 未登录或 token 无效时抛出的异常，由全局处理器转成 401。 */
    static class UnauthorizedException extends RuntimeException {
    }

    /**
     * 处理未授权异常：返回 401 和错误信息。
     *
     * @return 401 响应
     */
    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Map<String, String>> handleUnauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "unauthorized"));
    }

    /**
     * 处理参数或业务校验异常：返回 400 和错误信息。
     *
     * @param e 异常
     * @return 400 响应
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", e.getMessage()));
    }
}
