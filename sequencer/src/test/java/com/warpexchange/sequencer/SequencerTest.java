package com.warpexchange.sequencer;

import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
import com.warpexchange.common.event.EventType;
import com.warpexchange.common.event.SequencedEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 定序器单元测试：发号递增、previousId 成链、恢复启动、并发发号不重号。
 */
class SequencerTest {

    @Test
    void freshSequencerShouldStartAtOneAndChainPreviousId() {
        Sequencer sequencer = new Sequencer();
        assertEquals(0, sequencer.getLastSequenceId());

        SequencedEvent first = sequencer.sequenceDeposit(2, AssetType.USD, new BigDecimal("61000"));
        SequencedEvent second = sequencer.sequenceCreateOrder(2, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"));
        SequencedEvent third = sequencer.sequenceCancelOrder(2, 2);

        assertEquals(1, first.sequenceId());
        assertEquals(0, first.previousId());
        assertEquals(EventType.DEPOSIT, first.type());
        assertEquals(2, first.userId());
        assertEquals(AssetType.USD, first.assetType());
        assertEquals(new BigDecimal("61000"), first.amount());
        assertTrue(first.createdAt() > 0);

        assertEquals(2, second.sequenceId());
        assertEquals(1, second.previousId());
        assertEquals(EventType.CREATE_ORDER, second.type());
        assertEquals(2, second.userId());
        // 订单号即定序号
        assertEquals(second.sequenceId(), second.orderId());
        assertEquals(Direction.BUY, second.direction());
        assertEquals(new BigDecimal("60000"), second.price());
        assertEquals(new BigDecimal("1"), second.quantity());

        assertEquals(3, third.sequenceId());
        assertEquals(2, third.previousId());
        assertEquals(EventType.CANCEL_ORDER, third.type());
        assertEquals(2, third.userId());
        assertEquals(2, third.orderId());
        assertNull(third.direction());

        assertEquals(3, sequencer.getLastSequenceId());
    }

    @Test
    void restoreShouldContinueAfterGivenLastSequenceId() {
        Sequencer sequencer = new Sequencer(100);

        assertEquals(100, sequencer.getLastSequenceId());
        SequencedEvent event = sequencer.sequenceDeposit(3, AssetType.BTC, new BigDecimal("1"));

        assertEquals(101, event.sequenceId());
        assertEquals(100, event.previousId());
        assertEquals(101, sequencer.getLastSequenceId());
    }

    @Test
    void concurrentSequencingShouldNeverDuplicateOrSkipSequenceIds() throws Exception {
        int threads = 8;
        int perThread = 200;
        int total = threads * perThread;
        Sequencer sequencer = new Sequencer();
        Set<Long> sequenceIds = ConcurrentHashMap.newKeySet();
        List<SequencedEvent> events = new ArrayList<>();
        Object lock = new Object();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            final int threadNo = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        SequencedEvent event = switch (i % 3) {
                            case 0 -> sequencer.sequenceDeposit(2, AssetType.USD, BigDecimal.ONE);
                            case 1 -> sequencer.sequenceCreateOrder(2, Direction.BUY,
                                    new BigDecimal("60000"), BigDecimal.ONE);
                            default -> sequencer.sequenceCancelOrder(2, threadNo);
                        };
                        sequenceIds.add(event.sequenceId());
                        synchronized (lock) {
                            events.add(event);
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdownNow();

        // 序号唯一且连续：1..total 一个不多一个不少
        assertEquals(total, sequenceIds.size());
        assertEquals(total, sequencer.getLastSequenceId());
        TreeSet<Long> sorted = new TreeSet<>(sequenceIds);
        long expected = 1;
        for (long id : sorted) {
            assertEquals(expected++, id);
        }
        // 每个事件的 previousId 恰好等于前一个序号，链条完整
        for (SequencedEvent event : events) {
            assertEquals(event.sequenceId() - 1, event.previousId());
        }
    }
}
