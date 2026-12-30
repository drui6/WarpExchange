package com.warpexchange.sequencer;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式：直接构造各种类型的事件
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// 数据完整性异常：主键冲突时 Spring 抛出
import org.springframework.dao.DataIntegrityViolationException;
// JdbcTemplate：测试用内存库
import org.springframework.jdbc.core.JdbcTemplate;

// 金额类型
import java.math.BigDecimal;
// 事件列表
import java.util.List;

// 断言：相等 / 为空 / 抛异常
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 事件存储测试：落库往返、空字段处理、按序号排序、主键冲突与最大序号查询。
 */
class EventStoreTest {

    /** 测试用内存库的 JdbcTemplate，每个测试重新创建。 */
    private JdbcTemplate jdbcTemplate;
    /** 被测的事件存储，每个测试重新创建。 */
    private EventStore eventStore;

    /** 每个测试前准备独立的内存库。 */
    @BeforeEach
    void setUp() {
        jdbcTemplate = TestDatabase.newJdbcTemplate();
        // 构造被测事件存储
        eventStore = new EventStore(jdbcTemplate);
    }

    /** 三类事件落库后按原字段读回，无关字段保持 null。 */
    @Test
    void saveAndLoadAllShouldRoundTripAllEventTypes() {
        SequencedEvent deposit = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.BTC, new BigDecimal("1.5"));
        // 构造一笔下单事件
        SequencedEvent create = SequencedEvent.createOrder(2, 1, 2000L, 2,
                Direction.SELL, new BigDecimal("60000"), new BigDecimal("2"));
        // 构造一笔撤单事件
        SequencedEvent cancel = SequencedEvent.cancelOrder(3, 2, 3000L, 3, 2);

        // 三笔事件依次落库
        eventStore.save(deposit);
        // 落库下单事件
        eventStore.save(create);
        // 落库撤单事件
        eventStore.save(cancel);

        // 读出全部事件
        List<SequencedEvent> events = eventStore.loadAll();
        // 断言读出三笔
        assertEquals(3, events.size());

        // 校验第一笔充值事件
        SequencedEvent d = events.get(0);
        // 断言序号为 1
        assertEquals(1, d.sequenceId());
        assertEquals(0, d.previousId());
        assertEquals(1000L, d.createdAt());
        assertEquals("DEPOSIT", d.type().name());
        assertEquals(2, d.userId());
        assertEquals(0, d.orderId());
        assertEquals(AssetType.BTC, d.assetType());
        assertEquals(0, new BigDecimal("1.5").compareTo(d.amount()));
        assertNull(d.direction());
        assertNull(d.price());
        assertNull(d.quantity());

        // 校验第二笔下单事件
        SequencedEvent c = events.get(1);
        // 断言类型为下单
        assertEquals("CREATE_ORDER", c.type().name());
        assertEquals(2, c.orderId());
        assertEquals(Direction.SELL, c.direction());
        assertEquals(0, new BigDecimal("60000").compareTo(c.price()));
        assertEquals(0, new BigDecimal("2").compareTo(c.quantity()));
        assertNull(c.assetType());
        assertNull(c.amount());

        // 校验第三笔撤单事件
        SequencedEvent x = events.get(2);
        // 断言类型为撤单
        assertEquals("CANCEL_ORDER", x.type().name());
        assertEquals(3, x.userId());
        assertEquals(2, x.orderId());
        assertNull(x.direction());
        assertNull(x.price());
        assertNull(x.quantity());
        assertNull(x.assetType());
        assertNull(x.amount());
    }

    /** 即使乱序插入，loadAll 也按 sequenceId 升序返回。 */
    @Test
    void loadAllShouldOrderBySequenceIdAscending() {
        eventStore.save(SequencedEvent.deposit(2, 1, 2000L, 2,
                AssetType.USD, new BigDecimal("100")));
        // 先插入 2 号事件
        eventStore.save(SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("50")));

        // 读出全部事件
        List<SequencedEvent> events = eventStore.loadAll();

        // 断言按序号升序返回
        assertEquals(2, events.size());
        assertEquals(1, events.get(0).sequenceId());
        assertEquals(2, events.get(1).sequenceId());
    }

    /** 重复保存同一个 sequenceId 会被主键拦下抛异常。 */
    @Test
    void saveDuplicateSequenceIdShouldThrow() {
        SequencedEvent event = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100"));
        // 先保存一次
        eventStore.save(event);

        // 同一 sequenceId 再保存应抛主键冲突
        assertThrows(DataIntegrityViolationException.class, () -> eventStore.save(event));
        assertEquals(1, eventStore.loadAll().size());
    }

    /** 空表最大序号为 0，有事件后返回最大 sequenceId。 */
    @Test
    void maxSequenceIdShouldBeZeroWhenEmptyAndMaxAfterSaves() {
        assertEquals(0L, eventStore.maxSequenceId());

        // 保存 1 号事件
        eventStore.save(SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100")));
        // 再保存 5 号事件
        eventStore.save(SequencedEvent.deposit(5, 4, 2000L, 2,
                AssetType.USD, new BigDecimal("200")));

        // 断言最大序号为 5
        assertEquals(5L, eventStore.maxSequenceId());
        assertTrue(eventStore.loadAll().size() == 2);
    }
}
