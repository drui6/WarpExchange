package com.warpexchange.quotation;

import java.math.BigDecimal;

/**
 * K 线：一个时间桶内所有成交聚合出的开、高、低、收和成交量。
 *
 * <p>桶内第一笔成交决定开盘价，最后一笔决定收盘价，
 * 期间最高、最低价不断刷新，成交量累加。
 */
public class KLine {

    /** 桶起始时间戳。 */
    private final long startTime;
    /** 开盘价：桶内第一笔成交价。 */
    private final BigDecimal open;
    /** 最高价：桶内最高成交价。 */
    private BigDecimal high;
    /** 最低价：桶内最低成交价。 */
    private BigDecimal low;
    /** 收盘价：桶内最新成交价。 */
    private BigDecimal close;
    /** 成交量：桶内成交量之和。 */
    private BigDecimal volume;

    /** 用桶内第一笔成交创建 K 线：开高低收都是它，成交量就是它。 */
    public KLine(long startTime, BigDecimal price, BigDecimal quantity) {
        this.startTime = startTime;
        this.open = price;
        this.high = price;
        this.low = price;
        this.close = price;
        this.volume = quantity;
    }

    /** 用新成交更新 K 线：刷新最高最低收盘，累加成交量。 */
    public void update(BigDecimal price, BigDecimal quantity) {
        if (price.compareTo(high) > 0) {
            high = price;
        }
        if (price.compareTo(low) < 0) {
            low = price;
        }
        close = price;
        volume = volume.add(quantity);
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
}
