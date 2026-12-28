package com.warpexchange.quotation;

import com.warpexchange.quotation.QuotationService.Tick;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 行情服务单元测试：周期分桶、K 线聚合、多周期独立统计与最新价。
 */
class QuotationServiceTest {

    /** 分钟对齐的时间戳（1700000040000 / 60000 整除）。 */
    private static final long MINUTE_ALIGNED = 1_700_000_040_000L;

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }

    @Test
    void intervalsShouldHaveExpectedMillisAndAlignBuckets() {
        assertEquals(1_000L, KLineInterval.SECOND.millis());
        assertEquals(60_000L, KLineInterval.MINUTE.millis());
        assertEquals(3_600_000L, KLineInterval.HOUR.millis());
        assertEquals(86_400_000L, KLineInterval.DAY.millis());

        long timestamp = 1_700_000_123_456L;
        for (KLineInterval interval : KLineInterval.values()) {
            long bucket = interval.bucketStart(timestamp);
            assertEquals(0, bucket % interval.millis());
            assertTrue(bucket <= timestamp);
            assertTrue(timestamp - bucket < interval.millis());
        }
        // 恰好落在边界上的时刻就是桶起点
        assertEquals(MINUTE_ALIGNED, KLineInterval.MINUTE.bucketStart(MINUTE_ALIGNED));
        // 日 K 按 UTC 零点对齐
        long dayStart = KLineInterval.DAY.bucketStart(timestamp);
        assertEquals(0, dayStart % 86_400_000L);
    }

    @Test
    void firstTickShouldCreateOneKLinePerInterval() {
        QuotationService service = new QuotationService();
        long time = MINUTE_ALIGNED + 12_345L;

        service.onTick(new Tick(bd("60000"), bd("1.5"), time));

        for (KLineInterval interval : KLineInterval.values()) {
            List<KLine> kLines = service.getKLines(interval, 10);
            assertEquals(1, kLines.size(), interval.name());
            KLine kLine = kLines.get(0);
            assertEquals(interval.bucketStart(time), kLine.getStartTime());
            assertAmount("60000", kLine.getOpen());
            assertAmount("60000", kLine.getHigh());
            assertAmount("60000", kLine.getLow());
            assertAmount("60000", kLine.getClose());
            assertAmount("1.5", kLine.getVolume());
            assertEquals(1, kLine.getTradeCount());
        }
    }

    @Test
    void ticksInSameBucketShouldAggregateOhlcAndVolume() {
        QuotationService service = new QuotationService();
        long bucketStart = KLineInterval.MINUTE.bucketStart(MINUTE_ALIGNED);

        service.onTick(new Tick(bd("60000"), bd("1"), MINUTE_ALIGNED));
        service.onTick(new Tick(bd("61000"), bd("2"), MINUTE_ALIGNED + 10_000));
        service.onTick(new Tick(bd("59000"), bd("0.5"), MINUTE_ALIGNED + 20_000));
        service.onTick(new Tick(bd("60500"), bd("1"), MINUTE_ALIGNED + 30_000));

        List<KLine> kLines = service.getKLines(KLineInterval.MINUTE, 10);
        assertEquals(1, kLines.size());
        KLine kLine = kLines.get(0);
        assertEquals(bucketStart, kLine.getStartTime());
        assertAmount("60000", kLine.getOpen());
        assertAmount("61000", kLine.getHigh());
        assertAmount("59000", kLine.getLow());
        assertAmount("60500", kLine.getClose());
        assertAmount("4.5", kLine.getVolume());
        assertEquals(4, kLine.getTradeCount());
    }

    @Test
    void ticksAcrossBucketsShouldCreateSeparateKLinesInChronologicalOrder() {
        QuotationService service = new QuotationService();
        long base = 1_700_000_000_000L;

        service.onTick(new Tick(bd("60000"), bd("1"), base));
        service.onTick(new Tick(bd("60100"), bd("2"), base + 1_000));
        service.onTick(new Tick(bd("60200"), bd("3"), base + 2_000));

        List<KLine> seconds = service.getKLines(KLineInterval.SECOND, 10);
        assertEquals(3, seconds.size());
        assertAmount("60000", seconds.get(0).getOpen());
        assertAmount("60100", seconds.get(1).getOpen());
        assertAmount("60200", seconds.get(2).getOpen());
        assertTrue(seconds.get(0).getStartTime() < seconds.get(1).getStartTime());
        assertTrue(seconds.get(1).getStartTime() < seconds.get(2).getStartTime());

        // 这三笔在同一分钟内，分钟 K 只有一根，成交量合并
        List<KLine> minutes = service.getKLines(KLineInterval.MINUTE, 10);
        assertEquals(1, minutes.size());
        assertAmount("6", minutes.get(0).getVolume());
        assertAmount("60200", minutes.get(0).getClose());
    }

    @Test
    void getKLinesShouldReturnLatestLimitInOldToNewOrder() {
        QuotationService service = new QuotationService();
        long base = 1_700_000_040_000L;

        for (int i = 0; i < 5; i++) {
            // 每笔间隔一分钟，落在不同的分钟桶
            service.onTick(new Tick(bd(String.valueOf(60000 + i * 100)), bd("1"),
                    base + i * 60_000L));
        }

        List<KLine> latestTwo = service.getKLines(KLineInterval.MINUTE, 2);
        assertEquals(2, latestTwo.size());
        assertAmount("60300", latestTwo.get(0).getOpen());
        assertAmount("60400", latestTwo.get(1).getOpen());
        assertTrue(latestTwo.get(0).getStartTime() < latestTwo.get(1).getStartTime());

        assertEquals(5, service.getKLines(KLineInterval.MINUTE, 10).size());
        assertEquals(5, service.getKLines(KLineInterval.MINUTE, 5).size());
        assertTrue(service.getKLines(KLineInterval.MINUTE, 0).isEmpty());
    }

    @Test
    void lastPriceShouldBeNullBeforeTicksAndTrackLatestTick() {
        QuotationService service = new QuotationService();
        assertNull(service.getLastPrice());

        service.onTick(new Tick(bd("60000"), bd("1"), MINUTE_ALIGNED));
        assertAmount("60000", service.getLastPrice());

        service.onTick(new Tick(bd("59999.5"), bd("0.1"), MINUTE_ALIGNED + 1));
        assertAmount("59999.5", service.getLastPrice());
    }

    @Test
    void intervalsShouldBeAggregatedIndependently() {
        QuotationService service = new QuotationService();

        // 第一笔在分钟对齐点，第二笔在一分钟零 30 秒后
        service.onTick(new Tick(bd("60000"), bd("1"), MINUTE_ALIGNED));
        service.onTick(new Tick(bd("61000"), bd("2"), MINUTE_ALIGNED + 90_000));

        assertEquals(2, service.getKLines(KLineInterval.MINUTE, 10).size());
        assertEquals(2, service.getKLines(KLineInterval.SECOND, 10).size());
        // 两笔在同一小时、同一天
        assertEquals(1, service.getKLines(KLineInterval.HOUR, 10).size());
        assertEquals(1, service.getKLines(KLineInterval.DAY, 10).size());
        assertAmount("3", service.getKLines(KLineInterval.HOUR, 10).get(0).getVolume());
        assertAmount("60000", service.getKLines(KLineInterval.HOUR, 10).get(0).getOpen());
        assertAmount("61000", service.getKLines(KLineInterval.HOUR, 10).get(0).getClose());
    }
}
