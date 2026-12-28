package com.warpexchange.quotation;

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

    private final long startTime;
    private final BigDecimal open;
    private BigDecimal high;
    private BigDecimal low;
    private BigDecimal close;
    private BigDecimal volume;
    private long tradeCount;

    /** 第一笔 Tick 落桶时建 K 线，四个价格都是它。 */
    public KLine(long startTime, BigDecimal price, BigDecimal quantity) {
        this.startTime = startTime;
        this.open = price;
        this.high = price;
        this.low = price;
        this.close = price;
        this.volume = quantity;
        this.tradeCount = 1;
    }

    /** 后续 Tick 更新：刷新高低收盘，累加成交量。开盘价永不改变。 */
    public void update(BigDecimal price, BigDecimal quantity) {
        if (price.compareTo(high) > 0) {
            high = price;
        }
        if (price.compareTo(low) < 0) {
            low = price;
        }
        close = price;
        volume = volume.add(quantity);
        tradeCount++;
    }

    public long getStartTime() {
        return startTime;
    }

    public BigDecimal getOpen() {
        return open;
    }

    public BigDecimal getHigh() {
        return high;
    }

    public BigDecimal getLow() {
        return low;
    }

    public BigDecimal getClose() {
        return close;
    }

    public BigDecimal getVolume() {
        return volume;
    }

    public long getTradeCount() {
        return tradeCount;
    }
}
