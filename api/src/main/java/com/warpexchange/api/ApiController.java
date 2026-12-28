package com.warpexchange.api;

import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
import com.warpexchange.common.event.SequencedEvent;
import com.warpexchange.engine.MatchResult;
import com.warpexchange.engine.TradingEngine;
import com.warpexchange.sequencer.Sequencer;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * API 接口层：注册登录、资产、充值、下单、撤单、盘口。
 *
 * <p>每道写请求走同一条流水线：验 token → 校验参数 →
 * 定序器发号 → 引擎处理事件。参数校验是防毒事件的第一道墙：
 * 金额、价格、数量小于等于 0 的请求在这里就被拒，
 * 绝不进定序器，否则引擎抛异常会卡死整条事件链。
 *
 * <p>返回给客户端的是 DTO 记录，不是内部实体，
 * 内部字段怎么改都不影响接口，密码哈希等敏感字段也不会漏出去。
 */
@RestController
@RequestMapping("/api")
public class ApiController {

    private final UserService userService;
    private final Sequencer sequencer;
    private final TradingEngine tradingEngine;

    public ApiController(UserService userService, Sequencer sequencer,
                         TradingEngine tradingEngine) {
        this.userService = userService;
        this.sequencer = sequencer;
        this.tradingEngine = tradingEngine;
    }

    // ---------- 请求与响应 DTO ----------

    public record AuthRequest(String email, String password) {
    }

    public record DepositRequest(AssetType assetType, BigDecimal amount) {
    }

    public record CreateOrderRequest(Direction direction, BigDecimal price,
                                     BigDecimal quantity) {
    }

    public record AssetView(AssetType type, BigDecimal available, BigDecimal frozen) {
        static AssetView of(AssetEntity asset) {
            return new AssetView(asset.getType(), asset.getAvailable(), asset.getFrozen());
        }
    }

    public record OrderView(long orderId, long userId, Direction direction,
                            BigDecimal price, BigDecimal quantity,
                            BigDecimal unfilledQuantity, String status, long createdAt) {
        static OrderView of(OrderEntity order) {
            return new OrderView(order.getOrderId(), order.getUserId(),
                    order.getDirection(), order.getPrice(), order.getQuantity(),
                    order.getUnfilledQuantity(), order.getStatus().name(),
                    order.getCreatedAt());
        }
    }

    public record MatchView(long takerOrderId, long makerOrderId,
                            BigDecimal price, BigDecimal quantity) {
        static MatchView of(MatchResult match) {
            return new MatchView(match.takerOrder().getOrderId(),
                    match.makerOrder().getOrderId(), match.price(), match.quantity());
        }
    }

    public record CreateOrderResponse(boolean success, OrderView order,
                                      List<MatchView> matches) {
    }

    public record OrderBookView(List<OrderView> buyOrders, List<OrderView> sellOrders) {
    }

    // ---------- 注册登录 ----------

    @PostMapping("/register")
    public Map<String, Object> register(@RequestBody AuthRequest request) {
        UserService.User user = userService.register(request.email(), request.password());
        return Map.of("userId", user.id(), "email", user.email());
    }

    @PostMapping("/login")
    public UserService.LoginResult login(@RequestBody AuthRequest request) {
        return userService.login(request.email(), request.password());
    }

    // ---------- 资产与充值 ----------

    @GetMapping("/assets")
    public List<AssetView> assets(@RequestHeader(value = "Authorization", required = false)
                                  String authorization) {
        long userId = requireUserId(authorization);
        return tradingEngine.getAssets(userId).values().stream()
                .map(AssetView::of).toList();
    }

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
        tradingEngine.processEvent(event);
        return assets(authorization);
    }

    // ---------- 下单撤单 ----------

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
        TradingEngine.ProcessResult result = tradingEngine.processEvent(event);
        TradingEngine.CreateOrderResult orderResult = result.orderResult();
        return new CreateOrderResponse(orderResult.success(),
                orderResult.success() ? OrderView.of(orderResult.order()) : null,
                result.matches().stream().map(MatchView::of).toList());
    }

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
        tradingEngine.processEvent(event);
        boolean cancelled = target != null && target.getStatus() == OrderStatus.CANCELLED;
        return Map.of("orderId", orderId, "cancelled", cancelled);
    }

    @GetMapping("/orders")
    public List<OrderView> orders(@RequestHeader(value = "Authorization", required = false)
                                  String authorization) {
        long userId = requireUserId(authorization);
        return tradingEngine.getOrders(userId).stream().map(OrderView::of).toList();
    }

    // ---------- 盘口（公开） ----------

    @GetMapping("/orderbook")
    public OrderBookView orderBook() {
        return new OrderBookView(
                tradingEngine.getBuyBook().stream().map(OrderView::of).toList(),
                tradingEngine.getSellBook().stream().map(OrderView::of).toList());
    }

    // ---------- 工具与异常 ----------

    /** 从 Authorization: Bearer <token> 头解析 userId，无效抛 401。 */
    private long requireUserId(String authorization) {
        String token = authorization != null && authorization.startsWith("Bearer ")
                ? authorization.substring("Bearer ".length()) : null;
        Long userId = userService.authenticate(token);
        if (userId == null) {
            throw new UnauthorizedException();
        }
        return userId;
    }

    /** 金额类参数必须大于 0，非法请求不进定序器。 */
    private static void requirePositive(BigDecimal value, String field) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException(field + " must be greater than 0");
        }
    }

    static class UnauthorizedException extends RuntimeException {
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<Map<String, String>> handleUnauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Map.of("error", "unauthorized"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", e.getMessage()));
    }
}
