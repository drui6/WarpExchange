package com.warpexchange.quotation;

// JSON 树与序列化：读取引擎盘口并组装快照
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
// Redis 字符串模板：快照存储与发布订阅通知
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.beans.factory.annotation.Autowired;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;
// Spring 6 同步 HTTP 客户端：向独立引擎查询盘口
import org.springframework.web.client.RestClient;

// 金额类型
import java.math.BigDecimal;
// 列表与 Map 接口：组装快照 JSON 结构
import java.util.List;
import java.util.Map;

/**
 * 行情快照发布：把最新价、盘口、四周期 K 线组装成 JSON
 * 写进 Redis，并通过发布订阅通知推送系统。
 *
 * <p>快照是派生状态，丢了靠重放成交事件重建，
 * 所以 Redis 里不设过期、不用落库。
 */
@Component
public class SnapshotPublisher {

    /** Redis 快照键：推送系统可直接 GET 最新全量快照。 */
    public static final String SNAPSHOT_KEY = "market:snapshot";
    /** Redis 发布订阅频道：快照更新后通知推送系统广播。 */
    public static final String CHANNEL = "market-updated";

    /** 行情服务：提供最新价与四周期 K 线。 */
    private final QuotationService quotationService;
    /** Redis 模板：写快照并发布频道消息。 */
    private final StringRedisTemplate redisTemplate;
    /** JSON 序列化器：把快照 Map 转成字符串。 */
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** 引擎查询客户端：读取买盘与卖盘。 */
    private final RestClient engineClient;

    /**
     * 创建快照发布器：默认连本机独立引擎进程。
     *
     * @param quotationService 行情服务
     * @param redisTemplate    Redis 字符串模板
     */
    @Autowired
    public SnapshotPublisher(QuotationService quotationService,
                             StringRedisTemplate redisTemplate) {
        this(quotationService, redisTemplate, RestClient.create("http://localhost:8082"));
    }

    /**
     * 创建快照发布器：允许测试注入替身 RestClient。
     *
     * @param quotationService 行情服务
     * @param redisTemplate    Redis 字符串模板
     * @param engineClient     已配置好 baseUrl 的引擎 HTTP 客户端
     */
    SnapshotPublisher(QuotationService quotationService,
                      StringRedisTemplate redisTemplate, RestClient engineClient) {
        this.quotationService = quotationService;
        // 注入 Redis 模板
        this.redisTemplate = redisTemplate;
        // 注入引擎查询客户端
        this.engineClient = engineClient;
    }

    /** 组装并发布最新快照。 */
    public void publish() {
        try {
            JsonNode orderBook = engineClient.get()
                    .uri("/internal/orderbook").retrieve().body(JsonNode.class);
            // 取最新成交价
            BigDecimal lastPrice = quotationService.getLastPrice();
            // 组装快照：最新价、盘口、四周期 K 线、最近成交
            Map<String, Object> snapshot = Map.of(
                    "type", "market",
                    "lastPrice", lastPrice == null ? "" : fmt(lastPrice),
                    "buyOrders", orderBook.get("buyOrders"),
                    "sellOrders", orderBook.get("sellOrders"),
                    "klines", Map.of(
                            "SECOND", klineViews(KLineInterval.SECOND),
                            "MINUTE", klineViews(KLineInterval.MINUTE),
                            "HOUR", klineViews(KLineInterval.HOUR),
                            "DAY", klineViews(KLineInterval.DAY)),
                    "ticks", quotationService.getRecentTicks().stream()
                            .map(t -> Map.of(
                                    "price", fmt(t.price()),
                                    "quantity", fmt(t.quantity()),
                                    "createdAt", t.createdAt()))
                            .toList());
            // 序列化成 JSON 字符串
            String json = objectMapper.writeValueAsString(snapshot);
            // 写入 Redis 快照键供读取
            redisTemplate.opsForValue().set(SNAPSHOT_KEY, json);
            // 发布频道消息通知推送进程广播
            redisTemplate.convertAndSend(CHANNEL, json);
        } catch (Exception e) {
            System.out.println("快照发布失败：" + e.getMessage());
        }
    }

    /**
     * K 线视图：金额转字符串去尾零。
     *
     * @param interval K 线周期
     * @return 最近 60 根 K 线视图列表
     */
    private List<Map<String, Object>> klineViews(KLineInterval interval) {
        return quotationService.getKLines(interval, 60).stream()
                .map(k -> Map.<String, Object>of(
                        "startTime", k.getStartTime(),
                        "open", fmt(k.getOpen()),
                        "high", fmt(k.getHigh()),
                        "low", fmt(k.getLow()),
                        "close", fmt(k.getClose()),
                        "volume", fmt(k.getVolume()),
                        "tradeCount", k.getTradeCount()))
                .toList();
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
}
