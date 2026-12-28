package com.warpexchange.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.warpexchange.common.Direction;
import com.warpexchange.common.OrderEntity;
import com.warpexchange.common.OrderStatus;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class MatchingEngineTest {

    private long nextOrderId = 1L;

    private OrderEntity order(long sequenceId, long userId, Direction direction,
                              String price, String quantity) {
        return new OrderEntity(nextOrderId++, sequenceId, userId, direction,
                new BigDecimal(price), new BigDecimal(quantity), sequenceId * 1000L);
    }

    private void assertAmount(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                () -> "expected " + expected + " but was " + actual);
    }

    @Test
    void buyTakerShouldFullyMatchRestingSellMakerAtMakerPrice() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000", "1");
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");

        assertTrue(engine.processOrder(sell).isEmpty());
        assertEquals(1, engine.getSellBook().size());

        List<MatchResult> results = engine.processOrder(buy);

        assertEquals(1, results.size());
        MatchResult match = results.get(0);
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

    @Test
    void tradePriceShouldFollowMakerPriceWhenTakerIsWillingToPayMore() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity sell = order(1L, 3L, Direction.SELL, "49000", "1");
        OrderEntity buy = order(2L, 2L, Direction.BUY, "51000", "1");

        engine.processOrder(sell);
        List<MatchResult> results = engine.processOrder(buy);

        assertEquals(1, results.size());
        // 买方出价 51000，但卖方先挂 49000，按先挂单者的 49000 成交
        assertAmount("49000", results.get(0).price());
        assertAmount("1", results.get(0).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertTrue(engine.getBuyBook().isEmpty());
    }

    @Test
    void takerLargerThanMakerShouldLeaveRemainderRestingInOwnBook() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000", "0.3");
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");

        engine.processOrder(sell);
        List<MatchResult> results = engine.processOrder(buy);

        assertEquals(1, results.size());
        assertAmount("0.3", results.get(0).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, sell.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, buy.getStatus());
        assertAmount("0.7", buy.getUnfilledQuantity());

        // 卖盘清空，买方剩余 0.7 挂进买盘
        assertTrue(engine.getSellBook().isEmpty());
        List<OrderEntity> buyBook = engine.getBuyBook();
        assertEquals(1, buyBook.size());
        assertSame(buy, buyBook.get(0));
    }

    @Test
    void takerShouldEatMultipleMakersFromLowestSellPriceUp() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity s1 = order(1L, 11L, Direction.SELL, "50000", "0.4");
        OrderEntity s2 = order(2L, 12L, Direction.SELL, "50100", "0.4");
        OrderEntity s3 = order(3L, 13L, Direction.SELL, "50200", "0.4");
        OrderEntity s4 = order(4L, 14L, Direction.SELL, "50300", "0.5");
        engine.processOrder(s1);
        engine.processOrder(s2);
        engine.processOrder(s3);
        engine.processOrder(s4);

        OrderEntity buy = order(10L, 2L, Direction.BUY, "50200", "1.0");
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
        assertEquals(2, sellBook.size());
        assertSame(s3, sellBook.get(0));
        assertSame(s4, sellBook.get(1));
        assertTrue(engine.getBuyBook().isEmpty());
    }

    @Test
    void samePriceOrdersShouldMatchInSequenceIdOrder() {
        MatchingEngine engine = new MatchingEngine();
        // 故意乱序插入：定序号 5、2、8，同价 50000
        OrderEntity s5 = order(5L, 11L, Direction.SELL, "50000", "1");
        OrderEntity s2 = order(2L, 12L, Direction.SELL, "50000", "1");
        OrderEntity s8 = order(8L, 13L, Direction.SELL, "50000", "1");
        engine.processOrder(s5);
        engine.processOrder(s2);
        engine.processOrder(s8);

        // 盘口按定序号从小到大排队
        List<OrderEntity> sellBook = engine.getSellBook();
        assertEquals(3, sellBook.size());
        assertSame(s2, sellBook.get(0));
        assertSame(s5, sellBook.get(1));
        assertSame(s8, sellBook.get(2));

        // 买 1.5 个：先吃定序号 2（吃满 1），再吃定序号 5（吃 0.5 剩 0.5）
        OrderEntity buy = order(20L, 2L, Direction.BUY, "50000", "1.5");
        List<MatchResult> results = engine.processOrder(buy);

        assertEquals(2, results.size());
        assertSame(s2, results.get(0).makerOrder());
        assertAmount("1", results.get(0).quantity());
        assertSame(s5, results.get(1).makerOrder());
        assertAmount("0.5", results.get(1).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, s5.getStatus());
        assertAmount("0.5", s5.getUnfilledQuantity());

        List<OrderEntity> left = engine.getSellBook();
        assertEquals(2, left.size());
        assertSame(s5, left.get(0));
        assertSame(s8, left.get(1));
    }

    @Test
    void sellTakerShouldMatchHighestBuyPriceFirstAtMakerPrice() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity b1 = order(1L, 21L, Direction.BUY, "51000", "0.5");
        OrderEntity b2 = order(2L, 22L, Direction.BUY, "50500", "0.5");
        OrderEntity b3 = order(3L, 23L, Direction.BUY, "50000", "0.5");
        engine.processOrder(b1);
        engine.processOrder(b2);
        engine.processOrder(b3);

        // 买盘按出价从高到低排队
        List<OrderEntity> buyBook = engine.getBuyBook();
        assertEquals(3, buyBook.size());
        assertSame(b1, buyBook.get(0));
        assertSame(b2, buyBook.get(1));
        assertSame(b3, buyBook.get(2));

        // 卖 0.8 @ 50000：先吃最高买价 51000 的 0.5，再吃 50500 的 0.3
        OrderEntity sell = order(10L, 3L, Direction.SELL, "50000", "0.8");
        List<MatchResult> results = engine.processOrder(sell);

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
        assertEquals(2, leftBuy.size());
        assertSame(b2, leftBuy.get(0));
        assertSame(b3, leftBuy.get(1));
        assertTrue(engine.getSellBook().isEmpty());
    }

    @Test
    void ordersWithoutCrossedPriceShouldNotMatchAndRestInOwnBook() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity sell = order(1L, 3L, Direction.SELL, "51000", "1");
        engine.processOrder(sell);

        // 买单只出 50000，低于卖单要价 51000，配不上
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");
        assertTrue(engine.processOrder(buy).isEmpty());
        assertEquals(OrderStatus.OPEN, buy.getStatus());
        assertEquals(OrderStatus.OPEN, sell.getStatus());
        assertEquals(1, engine.getBuyBook().size());
        assertEquals(1, engine.getSellBook().size());

        // 卖单要价 52000，高于买盘最高出价 50000，也配不上
        OrderEntity sell2 = order(3L, 4L, Direction.SELL, "52000", "1");
        assertTrue(engine.processOrder(sell2).isEmpty());
        assertEquals(2, engine.getSellBook().size());
        assertEquals(1, engine.getBuyBook().size());
    }

    @Test
    void bigDecimalScaleDifferenceShouldStillCross() {
        MatchingEngine engine = new MatchingEngine();
        // 卖单 50000.00，买单 50000（scale 不同但数值相等），compareTo 应判交叉
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000.00", "1");
        OrderEntity buy = order(2L, 2L, Direction.BUY, "50000", "1");
        engine.processOrder(sell);

        List<MatchResult> results = engine.processOrder(buy);

        assertEquals(1, results.size());
        assertAmount("50000", results.get(0).price());
        assertAmount("1", results.get(0).quantity());
        assertEquals(OrderStatus.FULLY_FILLED, buy.getStatus());
        assertEquals(OrderStatus.FULLY_FILLED, sell.getStatus());
    }

    @Test
    void removeFromBookShouldRemoveRestingOrderAndReturnFalseWhenAbsent() {
        MatchingEngine engine = new MatchingEngine();
        OrderEntity sell = order(1L, 3L, Direction.SELL, "50000", "1");
        OrderEntity buy = order(2L, 2L, Direction.BUY, "49000", "1");
        engine.processOrder(sell);
        engine.processOrder(buy);

        assertTrue(engine.removeFromBook(sell));
        assertTrue(engine.getSellBook().isEmpty());
        assertFalse(engine.removeFromBook(sell));

        assertTrue(engine.removeFromBook(buy));
        assertTrue(engine.getBuyBook().isEmpty());

        // 已完全成交（从未挂簿）的订单摘不到
        OrderEntity sell2 = order(3L, 4L, Direction.SELL, "50000", "1");
        OrderEntity buy2 = order(4L, 2L, Direction.BUY, "50000", "1");
        engine.processOrder(sell2);
        assertEquals(1, engine.processOrder(buy2).size());
        assertFalse(engine.removeFromBook(sell2));
    }

    @Test
    void bookSnapshotsShouldBeImmutable() {
        MatchingEngine engine = new MatchingEngine();
        engine.processOrder(order(1L, 3L, Direction.SELL, "50000", "1"));

        List<OrderEntity> sellBook = engine.getSellBook();
        assertThrows(UnsupportedOperationException.class, () -> sellBook.clear());
        assertEquals(1, engine.getSellBook().size());
    }
}
