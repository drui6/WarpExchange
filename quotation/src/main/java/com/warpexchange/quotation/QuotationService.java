package com.warpexchange.quotation;

// 金额类型
import java.math.BigDecimal;
// 按枚举索引的 Map：K 线周期只有四种
import java.util.EnumMap;
// 列表接口
import java.util.List;
// Map 接口
import java.util.Map;
// 双端队列：最近成交环形队列
import java.util.Deque;
import java.util.concurrent.ConcurrentLinkedDeque;
// 红黑树：按桶起始时间排序存 K 线
import java.util.TreeMap;

/**
 * 行情服务：接收成交 Tick，聚合成四种周期的 K 线。
 *
 * <p>一笔 Tick 同时喂四个周期，各进各的桶。
 * 每种周期用 TreeMap 按桶起始时间排序存 K 线，
 * 取最近 N 根就是取尾部 N 条。
 *
 * <p>当前内存版，重启丢失。Redis 装好后 K 线写入 Redis，
 * API 查行情、推送系统推行情都从 Redis 读，
 * 行情服务重启时从历史成交重建。
 */
public class QuotationService {

    /**
     * 成交 Tick：一笔成交的价格、数量和时间。
     *
     * @param price     成交价
     * @param quantity  成交数量
     * @param createdAt 成交时间（毫秒时间戳）
     */
    public record Tick(BigDecimal price, BigDecimal quantity, long createdAt) {
    }

    /** 周期 →（桶起始时间 → K 线）。 */
    private final Map<KLineInterval, TreeMap<Long, KLine>> kLinesByInterval =
            new EnumMap<>(KLineInterval.class);

    /** 最新成交价，没成交过为 null。 */
    private BigDecimal lastPrice;

    /** 最近成交，最多保留 50 笔，新的在前。 */
    private final Deque<Tick> recentTicks = new ConcurrentLinkedDeque<>();

    /** 创建行情服务：为四种周期各初始化一个空的 K 线表。 */
    public QuotationService() {
        for (KLineInterval interval : KLineInterval.values()) {
            kLinesByInterval.put(interval, new TreeMap<>());
        }
    }

    /**
     * 接收一笔成交，更新四种周期 K 线和最新价。
     *
     * @param tick 成交 Tick
     */
    public synchronized void onTick(Tick tick) {
        // 最新成交价取这笔成交价
        lastPrice = tick.price();
        // 新成交插入队头，保证新的在前
        recentTicks.addFirst(new Tick(tick.price(), tick.quantity(), tick.createdAt()));
        // 超过 50 笔就淘汰最旧的
        while (recentTicks.size() > 50) {
            recentTicks.removeLast();
        }
        // 一笔 Tick 同时喂给四种周期
        for (KLineInterval interval : KLineInterval.values()) {
            long bucket = interval.bucketStart(tick.createdAt());
            // 取该周期的 K 线表
            TreeMap<Long, KLine> kLines = kLinesByInterval.get(interval);
            // 查当前时间桶是否已有 K 线
            KLine kLine = kLines.get(bucket);
            // 新桶：用这笔成交建一根新 K 线
            if (kLine == null) {
                kLines.put(bucket, new KLine(bucket, tick.price(), tick.quantity()));
            } else {
                kLine.update(tick.price(), tick.quantity());
            }
        }
    }

    /**
     * 取某周期最近 limit 根 K 线，按时间从旧到新。
     *
     * @param interval K 线周期
     * @param limit    最多返回多少根
     * @return 从旧到新排列的 K 线列表
     */
    public synchronized List<KLine> getKLines(KLineInterval interval, int limit) {
        List<KLine> all = List.copyOf(kLinesByInterval.get(interval).values());
        // 从末尾截取最近 limit 根
        int from = Math.max(0, all.size() - limit);
        // 返回从旧到新的切片
        return all.subList(from, all.size());
    }

    /** 最新成交价。 */
    public synchronized BigDecimal getLastPrice() {
        return lastPrice;
    }

    /** 最近成交，新的在前，最多 50 笔。 */
    public List<Tick> getRecentTicks() {
        return List.copyOf(recentTicks);
    }
}
