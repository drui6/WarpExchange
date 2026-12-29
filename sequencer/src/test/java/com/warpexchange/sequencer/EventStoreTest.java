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
        eventStore = new EventStore(jdbcTemplate);
    }

    /** 三类事件落库后按原字段读回，无关字段保持 null。 */
    @Test
    void saveAndLoadAllShouldRoundTripAllEventTypes() {
        SequencedEvent deposit = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.BTC, new BigDecimal("1.5"));
        SequencedEvent create = SequencedEvent.createOrder(2, 1, 2000L, 2,
                Direction.SELL, new BigDecimal("60000"), new BigDecimal("2"));
        SequencedEvent cancel = SequencedEvent.cancelOrder(3, 2, 3000L, 3, 2);

        eventStore.save(deposit);
        eventStore.save(create);
        eventStore.save(cancel);

        List<SequencedEvent> events = eventStore.loadAll();
        assertEquals(3, events.size());

        SequencedEvent d = events.get(0);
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

        SequencedEvent c = events.get(1);
        assertEquals("CREATE_ORDER", c.type().name());
        assertEquals(2, c.orderId());
        assertEquals(Direction.SELL, c.direction());
        assertEquals(0, new BigDecimal("60000").compareTo(c.price()));
        assertEquals(0, new BigDecimal("2").compareTo(c.quantity()));
        assertNull(c.assetType());
        assertNull(c.amount());

        SequencedEvent x = events.get(2);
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
        eventStore.save(SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("50")));

        List<SequencedEvent> events = eventStore.loadAll();

        assertEquals(2, events.size());
        assertEquals(1, events.get(0).sequenceId());
        assertEquals(2, events.get(1).sequenceId());
    }

    /** 重复保存同一个 sequenceId 会被主键拦下抛异常。 */
    @Test
    void saveDuplicateSequenceIdShouldThrow() {
        SequencedEvent event = SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100"));
        eventStore.save(event);

        assertThrows(DataIntegrityViolationException.class, () -> eventStore.save(event));
        assertEquals(1, eventStore.loadAll().size());
    }

    /** 空表最大序号为 0，有事件后返回最大 sequenceId。 */
    @Test
    void maxSequenceIdShouldBeZeroWhenEmptyAndMaxAfterSaves() {
        assertEquals(0L, eventStore.maxSequenceId());

        eventStore.save(SequencedEvent.deposit(1, 0, 1000L, 2,
                AssetType.USD, new BigDecimal("100")));
        eventStore.save(SequencedEvent.deposit(5, 4, 2000L, 2,
                AssetType.USD, new BigDecimal("200")));

        assertEquals(5L, eventStore.maxSequenceId());
        assertTrue(eventStore.loadAll().size() == 2);
    }
}
