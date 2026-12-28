package com.warpexchange.quotation;

/**
 * K 线周期：秒、分钟、小时、天。
 * 每种周期把时间切成等长桶，桶内成交聚合成一根 K 线。
 */
public enum KLineInterval {
    SECOND(1_000L),
    MINUTE(60_000L),
    HOUR(3_600_000L),
    DAY(86_400_000L);

    private final long millis;

    KLineInterval(long millis) {
        this.millis = millis;
    }

    public long millis() {
        return millis;
    }

    /**
     * 算某个时刻落在哪个桶，返回桶的起始时间戳。
     * 按 UTC 时间戳整除对齐，日 K 以 UTC 零点为界，
     * 展示时再转本地时区。
     */
    public long bucketStart(long timestamp) {
        return timestamp / millis * millis;
    }
}
