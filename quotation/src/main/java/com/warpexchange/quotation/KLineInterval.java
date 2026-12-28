package com.warpexchange.quotation;

/**
 * K 线周期：秒、分钟、小时、天。
 * 每种周期把时间切成等长桶，桶内成交聚合成一根 K 线。
 */
public enum KLineInterval {
    /** 秒线：1 秒一个桶。 */
    SECOND(1_000L),
    /** 分钟线：60 秒一个桶。 */
    MINUTE(60_000L),
    /** 小时线：3600 秒一个桶。 */
    HOUR(3_600_000L),
    /** 日线：86400 秒一个桶。 */
    DAY(86_400_000L);

    /** 每个桶的时长（毫秒）。 */
    private final long millis;

    /**
     * 构造周期枚举值。
     *
     * @param millis 桶时长（毫秒）
     */
    KLineInterval(long millis) {
        this.millis = millis;
    }

    /** 每个桶的时长（毫秒）。 */
    public long millis() {
        return millis;
    }

    /**
     * 算某个时刻落在哪个桶，返回桶的起始时间戳。
     * 按 UTC 时间戳整除对齐，日 K 以 UTC 零点为界，
     * 展示时再转本地时区。
     *
     * @param timestamp 毫秒时间戳
     * @return 所在桶的起始时间戳
     */
    public long bucketStart(long timestamp) {
        return timestamp / millis * millis;
    }
}
