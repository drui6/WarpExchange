package com.warpexchange.sequencer;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.EventType;
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.Test;

// 金额类型
import java.math.BigDecimal;
// 列表与有序集合，用于收集并发结果
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
// 并发容器与线程池工具
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
// 原子计数
import java.util.concurrent.atomic.AtomicInteger;

// 断言：相等 / 为空 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 定序器单元测试：发号递增、previousId 成链、恢复启动、并发发号不重号。
 */
class SequencerTest {

    /** 新启动从 1 开始发号，previousId 串成链，三种事件字段填写正确。 */
    @Test
    void freshSequencerShouldStartAtOneAndChainPreviousId() {
        Sequencer sequencer = new Sequencer();
        assertEquals(0, sequencer.getLastSequenceId());

        // 充值事件
        SequencedEvent first = sequencer.sequenceDeposit(2, AssetType.USD, new BigDecimal("61000"));
        // 下单事件
        SequencedEvent second = sequencer.sequenceCreateOrder(2, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1"));
        // 撤单事件
        SequencedEvent third = sequencer.sequenceCancelOrder(2, 2);

        // 断言序号从 1 开始递增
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

    /** 恢复启动：从传入的已有最大序号之后继续发号。 */
    @Test
    void restoreShouldContinueAfterGivenLastSequenceId() {
        Sequencer sequencer = new Sequencer(100);

        // 断言当前最大序号为 100
        assertEquals(100, sequencer.getLastSequenceId());
        // 再发一个号
        SequencedEvent event = sequencer.sequenceDeposit(3, AssetType.BTC, new BigDecimal("1"));

        // 断言序号续到 101
        assertEquals(101, event.sequenceId());
        assertEquals(100, event.previousId());
        assertEquals(101, sequencer.getLastSequenceId());
    }

    /** 多线程并发发号：序号不重复、不跳号，链条 previousId 始终等于前一个序号。 */
    @Test
    void concurrentSequencingShouldNeverDuplicateOrSkipSequenceIds() throws Exception {
        int threads = 8;
        // 每个线程发 200 个号
        int perThread = 200;
        // 总号数
        int total = threads * perThread;
        // 定序器从 0 开始
        Sequencer sequencer = new Sequencer();
        // 记录所有发出去的序号，用于查重
        Set<Long> sequenceIds = ConcurrentHashMap.newKeySet();
        // 收集所有事件，用于校验 previousId 链条
        List<SequencedEvent> events = new ArrayList<>();
        // 收集各线程拿到的序号
        Object lock = new Object();
        // 固定大小线程池
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        // 统一发令让线程同时起跑
        CountDownLatch start = new CountDownLatch(1);
        // 等待全部线程完成
        CountDownLatch done = new CountDownLatch(threads);

        // 提交并发发号任务
        for (int t = 0; t < threads; t++) {
            final int threadNo = t;
            // 线程任务：并发发号并记录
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
        // 同时放行所有线程
        start.countDown();
        // 等待全部线程在超时内结束
        assertTrue(done.await(10, TimeUnit.SECONDS));
        // 关闭线程池
        pool.shutdownNow();

        // 序号唯一且连续：1..total 一个不多一个不少
        assertEquals(total, sequenceIds.size());
        assertEquals(total, sequencer.getLastSequenceId());
        // 排序后逐个校验
        TreeSet<Long> sorted = new TreeSet<>(sequenceIds);
        // 期望从 1 开始连续递增
        long expected = 1;
        // 遍历序号
        for (long id : sorted) {
            assertEquals(expected++, id);
        }
        // 每个事件的 previousId 恰好等于前一个序号，链条完整
        for (SequencedEvent event : events) {
            assertEquals(event.sequenceId() - 1, event.previousId());
        }
    }
}
