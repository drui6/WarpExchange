package com.warpexchange.quotation;

// 金额类型
import java.math.BigDecimal;

/**
 * 一根 K 线：一个时间桶内所有成交的聚合。
 *
 * <p>四个价格：开盘是桶内第一笔成交价，收盘是最后一笔，
 * 最高最低是桶内极值。成交量是桶内数量总和。
 * 桶还没结束时 K 线是活的，每来一笔 Tick 就更新，
 * 这就是看盘时最后一根 K 线跳动的原因。
 */
public class KLine {

    /** 桶起始时间戳（按 UTC 对齐）。 */
    private final long startTime;
    /** 开盘价：桶内第一笔成交价，永不改变。 */
    private final BigDecimal open;
    /** 最高价：桶内最高成交价。 */
    private BigDecimal high;
    /** 最低价：桶内最低成交价。 */
    private BigDecimal low;
    /** 收盘价：桶内最新一笔成交价。 */
    private BigDecimal close;
    /** 成交量：桶内成交数量之和。 */
    private BigDecimal volume;
    /** 成交笔数：桶内 Tick 个数。 */
    private long tradeCount;

    /**
     * 第一笔 Tick 落桶时建 K 线，四个价格都是它。
     *
     * @param startTime 桶起始时间戳
     * @param price     第一笔成交价
     * @param quantity  第一笔成交数量
     */
    public KLine(long startTime, BigDecimal price, BigDecimal quantity) {
        this.startTime = startTime;
        // 开盘价取第一笔成交价
        this.open = price;
        // 最高价初始为第一笔成交价
        this.high = price;
        // 最低价初始为第一笔成交价
        this.low = price;
        // 收盘价初始为第一笔成交价
        this.close = price;
        // 成交量初始为第一笔成交数量
        this.volume = quantity;
        // 成交笔数初始为 1
        this.tradeCount = 1;
    }

    /**
     * 后续 Tick 更新：刷新高低收盘，累加成交量。开盘价永不改变。
     *
     * @param price    本次成交价
     * @param quantity 本次成交数量
     */
    public void update(BigDecimal price, BigDecimal quantity) {
        // 创新高则刷新最高价
        if (price.compareTo(high) > 0) {
            high = price;
        }
        // 创新低则刷新最低价
        if (price.compareTo(low) < 0) {
            low = price;
        }
        // 收盘价始终取最新一笔成交价
        close = price;
        // 累加成交量
        volume = volume.add(quantity);
        // 成交笔数加一
        tradeCount++;
    }

    /** 桶起始时间戳。 */
    public long getStartTime() {
        return startTime;
    }

    /** 开盘价。 */
    public BigDecimal getOpen() {
        return open;
    }

    /** 最高价。 */
    public BigDecimal getHigh() {
        return high;
    }

    /** 最低价。 */
    public BigDecimal getLow() {
        return low;
    }

    /** 收盘价。 */
    public BigDecimal getClose() {
        return close;
    }

    /** 成交量。 */
    public BigDecimal getVolume() {
        return volume;
    }

    /** 成交笔数。 */
    public long getTradeCount() {
        return tradeCount;
    }
}
