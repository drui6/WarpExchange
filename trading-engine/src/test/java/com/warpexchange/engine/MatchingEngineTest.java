package com.warpexchange.engine;

// 断言：相等 / 不相等 / 同一实例 / 抛异常 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 公共模型：买卖方向、订单实体、订单状态
import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
// 金额类型
import java.math.BigDecimal;
// 列表容器
import java.util.List;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

/**
 * 撮合引擎单元测试：价格优先、时间优先、Taker/Maker 成交价规则、部分成交挂簿和摘单。
 */
class MatchingEngineTest {

    /** 自增订单号，保证每个测试内订单 ID 唯一。 */
    private long nextOrderId = 1L;

    /**
     * 构造一笔测试订单，订单 ID 自增。
     *
     * @param sequenceId 定序号（决定同价排队顺序）
     * @param userId     用户 ID
     * @param direction  买卖方向
     * @param price      价格字符串
     * @param quantity   数量字符串
     * @return 新订单
     */
    private OrderEntity order(long sequenceId, long userId, Direction direction,
                              String price, String quantity) {
        return new OrderEntity(nextOrderId++, sequenceId, userId, direction,
                new BigDecimal(price), new BigDecimal(quantity), sequenceId * 1000L);
    }

    /**
     * 断言金额相等，用 compareTo 避免 BigDecimal 精度差异。
     *
     * @param expected 期望金额字符串
     * @param actual   实际金额
     */
    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but was " + actual);
    }

    /** 买单 Taker 完全吃掉卖单 Maker：按 Maker 价成交，双方完全成交并清空盘口。 */
    @Test
    void buyTakerShouldFullyMatchRestingSellMakerAtMakerPrice() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单先挂 1 BTC @ 50000
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000", "1");
        // 买单出同价 50000 买 1 BTC
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");

        // 卖单无对手，挂进卖盘
        assertTrue(engine.processOrder(sell).isEmpty());
        assertEquals(1, engine.getSellBook().size());

        // 买单吃单，产生一笔成交
        List<MatchResult> results = engine.processOrder(buy);

        // 成交一笔，核对买卖双方与成交价量
        assertEquals(1, results.size());
        // 取成交结果
        MatchResult match = results.get(0);
        // 买单是 Taker、卖单是 Maker
        assertSame(buy, match.takerOrder());
        assertSame(sell, match.makerOrder());
        assertAmount("50000", match.price());
        assertAmount("1", match.quantity());

        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertEquals(OrderStatus.FULLY_FILLED, sell.getStatus());
        assertAmount("0", buy.getUnfilledQuantity());
        assertAmount("0", sell.getUnfilledQuantity());
        assertTrue(engine.getBuyBook().isEmpty());
        assertTrue(engine.getSellBook().isEmpty());
    }

    /** Taker 出价高于 Maker 要价时，成交价仍按 Maker 的挂单价。 */
    @Test
    void tradePriceShouldFollowMakerPriceWhenTakerIsWillingToPayMore() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单挂 1 BTC @ 49000
        OrderEntity sell = order(1L, 3L, Direction.SELL, "49000", "1");
        // 买单出 51000 买 1 BTC
        OrderEntity buy = order(2L, 2L, Direction.BUY, "51000", "1");

        // 卖单先挂簿
        engine.processOrder(sell);
        // 买单吃单，产生一笔成交
        List<MatchResult> results = engine.processOrder(buy);

        // 成交一笔，核对成交价与数量
        assertEquals(1, results.size());
        // 买方出价 51000，但卖方先挂 49000，按先挂单者的 49000 成交
        assertAmount("49000", results.get(0).price());
        assertAmount("1", results.get(0).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertTrue(engine.getBuyBook().isEmpty());
    }

    /** Taker 数量大于 Maker 时，吃完后剩余部分转 Maker 挂进自己的盘口。 */
    @Test
    void takerLargerThanMakerShouldLeaveRemainderRestingInOwnBook() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单只挂 0.3 BTC @ 50000
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000", "0.3");
        // 买单要买 1 BTC @ 50000
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");

        // 卖单先挂簿
        engine.processOrder(sell);
        // 买单吃单，吃掉 0.3 剩 0.7
        List<MatchResult> results = engine.processOrder(buy);

        // 成交一笔，核对成交量与双方状态
        assertEquals(1, results.size());
        assertAmount("0.3", results.get(0).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, sell.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.getStatus());
        assertAmount("0.7", buy.getUnfilledQuantity());

        // 卖盘清空，买方剩余 0.7 挂进买盘
        assertTrue(engine.getSellBook().isEmpty());
        // 取买盘核对剩余挂单
        List<OrderEntity> buyBook = engine.getBuyBook();
        // 买盘有一笔剩余挂单
        assertEquals(1, buyBook.size());
        assertSame(buy, buyBook.get(0));
    }

    /** 大买单从最低卖价开始逐档吃单，价格不够的档位不吃。 */
    @Test
    void takerShouldEatMultipleMakersFromLowestSellPriceUp() {
        MatchingEngine engine = new MatchingEngine();
        // 四笔卖单按价格从低到高排列
        OrderEntity s1 = order(1L, 11L, Direction.SELL, "50000", "0.4");
        // 卖单 2：0.4 BTC @ 50100
        OrderEntity s2 = order(2L, 12L, Direction.SELL, "50100", "0.4");
        // 卖单 3：0.4 BTC @ 50200
        OrderEntity s3 = order(3L, 13L, Direction.SELL, "50200", "0.4");
        // 卖单 4：0.5 BTC @ 50300
        OrderEntity s4 = order(4L, 14L, Direction.SELL, "50300", "0.5");
        // 四笔卖单依次挂簿
        engine.processOrder(s1);
        // 卖单 2 挂簿
        engine.processOrder(s2);
        // 卖单 3 挂簿
        engine.processOrder(s3);
        // 卖单 4 挂簿
        engine.processOrder(s4);

        // 买单出 50200 买 1.0 BTC
        OrderEntity buy = order(10L, 2L, Direction.BUY, "50200", "1.0");
        // 买单逐档吃单，产生三笔成交
        List<MatchResult> results = engine.processOrder(buy);

        // 依次吃 50000 的 0.4、50100 的 0.4、50200 的 0.2；50300 出价不够不吃
        assertEquals(3, results.size());
        assertAmount("50000", results.get(0).price());
        assertAmount("0.4", results.get(0).quantity());
        assertSame(s1, results.get(0).makerOrder());
        assertAmount("50100", results.get(1).price());
        assertAmount("0.4", results.get(1).quantity());
        assertSame(s2, results.get(1).makerOrder());
        assertAmount("50200", results.get(2).price());
        assertAmount("0.2", results.get(2).quantity());
        assertSame(s3, results.get(2).makerOrder());

        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertEquals(OrderStatus.FULLY_FILLED, s1.getStatus());
        assertEquals(OrderStatus.FULLY_FILLED, s2.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, s3.getStatus());
        assertAmount("0.2", s3.getUnfilledQuantity());
        assertEquals(OrderStatus.OPEN, s4.getStatus());

        // 卖盘剩 s3(0.2) 和 s4(0.5)，按价格升序
        List<OrderEntity> sellBook = engine.getSellBook();
        // 卖盘剩两笔挂单
        assertEquals(2, sellBook.size());
        assertSame(s3, sellBook.get(0));
        assertSame(s4, sellBook.get(1));
        assertTrue(engine.getBuyBook().isEmpty());
    }

    /** 同价订单按定序号从小到大排队和成交（时间优先）。 */
    @Test
    void samePriceOrdersShouldMatchInSequenceIdOrder() {
        MatchingEngine engine = new MatchingEngine();
        // 故意乱序插入：定序号 5、2、8，同价 50000
        OrderEntity s5 = order(5L, 11L, Direction.SELL, "50000", "1");
        // 卖单定序号 2，应排在最前
        OrderEntity s2 = order(2L, 12L, Direction.SELL, "50000", "1");
        // 卖单定序号 8，应排在最后
        OrderEntity s8 = order(8L, 13L, Direction.SELL, "50000", "1");
        // 乱序挂簿：先 5、再 2、再 8
        engine.processOrder(s5);
        // 挂入定序号 2 的卖单
        engine.processOrder(s2);
        // 挂入定序号 8 的卖单
        engine.processOrder(s8);

        // 盘口按定序号从小到大排队
        List<OrderEntity> sellBook = engine.getSellBook();
        // 卖盘三笔挂单按定序号升序排列
        assertEquals(3, sellBook.size());
        assertSame(s2, sellBook.get(0));
        assertSame(s5, sellBook.get(1));
        assertSame(s8, sellBook.get(2));

        // 买 1.5 个：先吃定序号 2（吃满 1），再吃定序号 5（吃 0.5 剩 0.5）
        OrderEntity buy = order(20L, 2L, Direction.BUY, "50000", "1.5");
        // 买单吃单，产生两笔成交
        List<MatchResult> results = engine.processOrder(buy);

        // 先吃定序号 2 的卖单，再吃定序号 5 的卖单
        assertEquals(2, results.size());
        assertSame(s2, results.get(0).makerOrder());
        assertAmount("1", results.get(0).quantity());
        assertSame(s5, results.get(1).makerOrder());
        assertAmount("0.5", results.get(1).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, s5.getStatus());
        assertAmount("0.5", s5.getUnfilledQuantity());

        // 取卖盘剩余挂单
        List<OrderEntity> left = engine.getSellBook();
        // 剩 s5 和 s8 两笔
        assertEquals(2, left.size());
        assertSame(s5, left.get(0));
        assertSame(s8, left.get(1));
    }

    /** 卖单 Taker 先吃最高买价，成交价按买单 Maker 的出价。 */
    @Test
    void sellTakerShouldMatchHighestBuyPriceFirstAtMakerPrice() {
        MatchingEngine engine = new MatchingEngine();
        // 三笔买单按出价从高到低排列
        OrderEntity b1 = order(1L, 21L, Direction.BUY, "51000", "0.5");
        // 买单 2：0.5 BTC @ 50500
        OrderEntity b2 = order(2L, 22L, Direction.BUY, "50500", "0.5");
        // 买单 3：0.5 BTC @ 50000
        OrderEntity b3 = order(3L, 23L, Direction.BUY, "50000", "0.5");
        // 三笔买单依次挂簿
        engine.processOrder(b1);
        // 买单 2 挂簿
        engine.processOrder(b2);
        // 买单 3 挂簿
        engine.processOrder(b3);

        // 买盘按出价从高到低排队
        List<OrderEntity> buyBook = engine.getBuyBook();
        // 买盘三笔挂单按出价降序排列
        assertEquals(3, buyBook.size());
        assertSame(b1, buyBook.get(0));
        assertSame(b2, buyBook.get(1));
        assertSame(b3, buyBook.get(2));

        // 卖 0.8 @ 50000：先吃最高买价 51000 的 0.5，再吃 50500 的 0.3
        OrderEntity sell = order(10L, 3L, Direction.SELL, "50000", "0.8");
        // 卖单吃单，产生两笔成交
        List<MatchResult> results = engine.processOrder(sell);

        // 先吃 51000 的 0.5，再吃 50500 的 0.3
        assertEquals(2, results.size());
        assertAmount("51000", results.get(0).price());
        assertAmount("0.5", results.get(0).quantity());
        assertSame(b1, results.get(0).makerOrder());
        assertAmount("50500", results.get(1).price());
        assertAmount("0.3", results.get(1).quantity());
        assertSame(b2, results.get(1).makerOrder());

        assertEquals(OrderStatus.FULLY_FILLED, sell.getStatus());
        assertEquals(OrderStatus.FULLY_FILLED, b1.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, b2.getStatus());
        assertAmount("0.2", b2.getUnfilledQuantity());
        assertEquals(OrderStatus.OPEN, b3.getStatus());

        // 买盘剩 b2(0.2) 和 b3(0.5)
        List<OrderEntity> leftBuy = engine.getBuyBook();
        // 买盘剩 b2 和 b3 两笔
        assertEquals(2, leftBuy.size());
        assertSame(b2, leftBuy.get(0));
        assertSame(b3, leftBuy.get(1));
        assertTrue(engine.getSellBook().isEmpty());
    }

    /** 价格不交叉时买卖双方都不成交，各自挂进自己的盘口。 */
    @Test
    void ordersWithoutCrossedPriceShouldNotMatchAndRestInOwnBook() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单挂 1 BTC @ 51000
        OrderEntity sell = order(1L, 3L, Direction.SELL, "51000", "1");
        // 卖单先挂簿
        engine.processOrder(sell);

        // 买单只出 50000，低于卖单要价 51000，配不上
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");
        // 买单出价 50000 低于要价，不成交挂入买盘
        assertTrue(engine.processOrder(buy).isEmpty());
        assertEquals(OrderStatus.OPEN, buy.getStatus());
        assertEquals(OrderStatus.OPEN, sell.getStatus());
        assertEquals(1, engine.getBuyBook().size());
        assertEquals(1, engine.getSellBook().size());

        // 卖单要价 52000，高于买盘最高出价 50000，也配不上
        OrderEntity sell2 = order(3L, 4L, Direction.SELL, "52000", "1");
        // 卖单要价 52000 高于买盘最高价，不成交
        assertTrue(engine.processOrder(sell2).isEmpty());
        assertEquals(2, engine.getSellBook().size());
        assertEquals(1, engine.getBuyBook().size());
    }

    /** 价格数值相等但 BigDecimal 精度不同（50000.00 与 50000）仍应判为交叉成交。 */
    @Test
    void bigDecimalScaleDifferenceShouldStillCross() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单 50000.00，买单 50000（scale 不同但数值相等），compareTo 应判交叉
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000.00", "1");
        // 买单出 50000（无小数位），数值与卖单相等
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");
        // 卖单先挂簿
        engine.processOrder(sell);

        // 买单吃单，产生一笔成交
        List<MatchResult> results = engine.processOrder(buy);

        // 精度不同仍判交叉成交，核对成交价量
        assertEquals(1, results.size());
        assertAmount("50000", results.get(0).price());
        assertAmount("1", results.get(0).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertEquals(OrderStatus.FULLY_FILLED, sell.getStatus());
    }

    /** 从盘口摘单成功返回 true，订单不在盘口返回 false。 */
    @Test
    void removeFromBookShouldRemoveRestingOrderAndReturnFalseWhenAbsent() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单与买单分处两个盘口
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000", "1");
        // 买单出 49000 挂入买盘
        OrderEntity buy = order(2L, 2L, Direction.BUY, "49000", "1");
        // 卖单挂簿
        engine.processOrder(sell);
        // 买单挂簿
        engine.processOrder(buy);

        // 从卖盘摘单成功，重复摘单返回 false
        assertTrue(engine.removeFromBook(sell));
        assertTrue(engine.getSellBook().isEmpty());
        assertFalse(engine.removeFromBook(sell));

        assertTrue(engine.removeFromBook(buy));
        assertTrue(engine.getBuyBook().isEmpty());

        // 已完全成交（从未挂簿）的订单摘不到
        OrderEntity sell2 = order(3L, 4L, Direction.SELL, "50000", "1");
        // 买单 2 出 50000 与卖单 2 完全成交
        OrderEntity buy2 = order(4L, 2L, Direction.BUY, "50000", "1");
        // 卖单 2 挂簿
        engine.processOrder(sell2);
        // 成交一笔，双方都不在盘口
        assertEquals(1, engine.processOrder(buy2).size());
        assertFalse(engine.removeFromBook(sell2));
    }

    /** 盘口快照是不可变副本，外部不能修改。 */
    @Test
    void bookSnapshotsShouldBeImmutable() {
        MatchingEngine engine = new MatchingEngine();
        // 挂一笔卖单
        engine.processOrder(order(1L, 3L, Direction.SELL, "50000", "1"));

        // 取盘口快照并尝试修改
        List<OrderEntity> sellBook = engine.getSellBook();
        // 快照不可变，clear 抛异常且原盘口不变
        assertThrows(UnsupportedOperationException.class, () -> sellBook.clear());
        assertEquals(1, engine.getSellBook().size());
    }
}
