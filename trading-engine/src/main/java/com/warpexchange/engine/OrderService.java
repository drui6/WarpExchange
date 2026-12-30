package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向、订单实体
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
// 金额类型
import java.math.BigDecimal;
// 列表接口
import java.util.List;
// Map 接口
import java.util.Map;
// 比较器：历史订单按创建时间倒序
import java.util.Comparator;
// 并发安全的 Map：活动订单双索引与全量档案
import java.util.concurrent.ConcurrentHashMap;

/**
 * 订单系统：管理所有活动订单（未完全成交、未撤销的订单）。
 *
 * <p>内存里只放活动订单。订单完全成交或撤销后移出内存，
 * 写入数据库变历史订单，查历史走数据库。内存只装热数据。
 *
 * <p>两个查询需求，建两个索引：
 * <ul>
 *   <li>按订单 ID 查：撤单、成交回报时用；</li>
 *   <li>按用户 ID 查：用户看自己挂了哪些单时用。</li>
 * </ul>
 * 同一个订单对象在两个 Map 里各存一份引用，增删必须两处同步，
 * 漏一处状态就乱。这和数据库建索引一个道理，用空间换查询速度。
 */
public class OrderService {
    /** 资产系统：创建订单前先冻结资产。 */
    private final AssetService assetService;
    /** 活动订单索引一：订单 ID → 订单。 */
    private final Map<Long, OrderEntity> activeOrders = new ConcurrentHashMap<>();
    /** 活动订单索引二：用户 ID →（订单 ID → 订单）。 */
    private final Map<Long, Map<Long, OrderEntity>> userOrders = new ConcurrentHashMap<>();
    /** 全部订单档案：含已成交、已撤销，供历史查询。 */
    private final Map<Long, OrderEntity> allOrders = new ConcurrentHashMap<>();

    /**
     * 创建订单服务。
     *
     * @param assetService 资产系统，建单前先冻结资产
     */
    public OrderService(AssetService assetService) {
        this.assetService = assetService;
    }

    /**
     * 创建订单：先冻结资产，成功才登记。
     *
     * <p>冻结金额：买单冻价格 × 数量的 USD（最多花这么多），
     * 卖单冻数量个 BTC（要卖的币先扣住）。
     *
     * @return 创建成功的订单；余额不足冻结失败时返回 null，表示下单失败
     */
    public OrderEntity createOrder(long sequenceId, long orderId, long userId,
                                   Direction direction, BigDecimal price,
                                   BigDecimal quantity, long createdAt) {
        // 第一步：冻结。买单冻钱，卖单冻币
        boolean frozen = switch (direction) {
            case BUY -> assetService.freeze(userId, AssetType.USD, price.multiply(quantity));
            case SELL -> assetService.freeze(userId, AssetType.BTC, quantity);
        };
        // 冻结失败（余额不足）返回 null，下单失败
        if (!frozen) {
            return null;
        }
        // 第二步：建订单，登记进两个索引
        OrderEntity order = new OrderEntity(orderId, sequenceId, userId,
                direction, price, quantity, createdAt);
        // 登记订单 ID 索引
        activeOrders.put(orderId, order);
        // 登记用户订单索引，该用户第一笔单时自动建子 Map
        userOrders.computeIfAbsent(userId, id -> new ConcurrentHashMap<>())
                .put(orderId, order);
        // 写入全量档案，成交或撤销后仍保留
        allOrders.put(order.getOrderId(), order);
        // 返回创建成功的订单
        return order;
    }

    /** 按订单 ID 查活动订单，没有返回 null。 */
    public OrderEntity getOrder(long orderId) {
        return activeOrders.get(orderId);
    }

    /** 查某个用户全部活动订单。 */
    public List<OrderEntity> getOrders(long userId) {
        Map<Long, OrderEntity> orders = userOrders.get(userId);
        // 用户没有活动订单返回空列表
        return orders == null ? List.of() : List.copyOf(orders.values());
    }

    /** 查某用户全部订单，按创建时间倒序。 */
    public List<OrderEntity> getAllOrders(long userId) {
        return allOrders.values().stream()
                .filter(order -> order.getUserId() == userId)
                .sorted(Comparator.comparingLong(OrderEntity::getCreatedAt).reversed())
                .toList();
    }

    /**
     * 把订单移出活动名单（完全成交或撤销后调用）。
     * 两个索引都要删，删不到说明状态已经乱了，直接抛异常暴露问题。
     */
    public void removeOrder(OrderEntity order) {
        if (activeOrders.remove(order.getOrderId()) == null) {
            throw new IllegalStateException("order not found: " + order.getOrderId());
        }
        // 取该用户的活动订单子 Map
        Map<Long, OrderEntity> orders = userOrders.get(order.getUserId());
        // 用户索引里删不到说明状态已乱
        if (orders == null || orders.remove(order.getOrderId()) == null) {
            throw new IllegalStateException("user order not found: " + order.getOrderId());
        }
    }
}
