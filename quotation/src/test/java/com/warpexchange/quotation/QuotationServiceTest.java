package com.warpexchange.quotation;

// 行情服务的成交 Tick 类型
import com.warpexchange.quotation.QuotationService.Tick;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;
// 列表容器
import java.util.List;

// 断言：相等 / 为空 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 行情服务单元测试：周期分桶、K 线聚合、多周期独立统计与最新价。
 */
class QuotationServiceTest {

    /** 分钟对齐的时间戳（1700000040000 / 60000 整除）。 */
    private static final long MINUTE_ALIGNED = 1_700_000_040_000L;

    /**
     * 把字符串转成 BigDecimal。
     *
     * @param value 数值字符串
     * @return 对应的 BigDecimal
     */
    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    /**
     * 断言金额相等，用 compareTo 避免 BigDecimal 精度差异。
     *
     * @param expected 期望金额字符串
     * @param actual   实际金额
     */
    private static void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual),
                "expected " + expected + " but was " + actual);
    }

    /** 四种周期的毫秒数和分桶对齐规则（UTC 整除）。 */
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

    /** 首笔 Tick 在四种周期各生成一根 K 线，开高低收相等、成交量为该笔数量、笔数为 1。 */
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

    /** 同一桶内多笔 Tick 聚合：开高低收、成交量和成交笔数正确。 */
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

    /** 跨桶 Tick 生成多根 K 线，按时间从旧到新排列；同分钟内的多笔合并到分钟线。 */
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

    /** 取最近 limit 根 K 线，按时间从旧到新；limit 超过总数取全部，0 返回空。 */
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

    /** 最新价：没成交过为 null，之后始终等于最后一笔 Tick 的价格。 */
    @Test
    void lastPriceShouldBeNullBeforeTicksAndTrackLatestTick() {
        QuotationService service = new QuotationService();
        assertNull(service.getLastPrice());

        service.onTick(new Tick(bd("60000"), bd("1"), MINUTE_ALIGNED));
        assertAmount("60000", service.getLastPrice());

        service.onTick(new Tick(bd("59999.5"), bd("0.1"), MINUTE_ALIGNED + 1));
        assertAmount("59999.5", service.getLastPrice());
    }

    /** 最近成交：新的在前，最多保留 50 笔，超出后淘汰最旧的。 */
    @Test
    void recentTicksShouldKeepLatestFiftyInNewestFirstOrder() {
        QuotationService service = new QuotationService();
        assertTrue(service.getRecentTicks().isEmpty());

        for (int i = 0; i < 60; i++) {
            service.onTick(new Tick(bd(String.valueOf(60000 + i)), bd("1"),
                    MINUTE_ALIGNED + i * 1000L));
        }

        List<Tick> ticks = service.getRecentTicks();
        assertEquals(50, ticks.size());
        // 最新一笔在最前，最旧保留的是第 10 笔（价格 60010）
        assertAmount("60059", ticks.get(0).price());
        assertEquals(MINUTE_ALIGNED + 59_000L, ticks.get(0).createdAt());
        assertAmount("60010", ticks.get(49).price());
        assertEquals(MINUTE_ALIGNED + 10_000L, ticks.get(49).createdAt());
    }

    /** 四种周期各自独立聚合：跨分钟但同小时的两笔，分钟线两根、小时线和日线各一根。 */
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
