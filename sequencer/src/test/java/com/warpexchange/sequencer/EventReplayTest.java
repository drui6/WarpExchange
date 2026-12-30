package com.warpexchange.sequencer;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// JdbcTemplate：测试用内存库
import org.springframework.jdbc.core.JdbcTemplate;

// 金额类型
import java.math.BigDecimal;
// 列表接口
import java.util.List;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 事件重放恢复测试：模拟 API 进程重启，用落库事件给定序器续号。
 * 账本恢复由独立引擎负责，行情由 quotation 进程重放成交重建。
 */
class EventReplayTest {

    /** 重启后事件表续号不断链，新事件从最大序号 + 1 继续。 */
    @Test
    void replayShouldRestoreSequenceFromEventTable() {
        JdbcTemplate jdbcTemplate = TestDatabase.newJdbcTemplate();
        EventStore store = new EventStore(jdbcTemplate);
        // 用库中最大序号恢复定序器
        Sequencer sequencer = new Sequencer(store.maxSequenceId());

        // 模拟重启前落库的四笔事件
        SequencedEvent depositSeller = sequencer.sequenceDeposit(
                2, AssetType.BTC, new BigDecimal("1"));
        // 充值事件：买家充 61000 USD
        SequencedEvent depositBuyer = sequencer.sequenceDeposit(
                3, AssetType.USD, new BigDecimal("61000"));
        // 卖单：卖家挂 1 BTC
        SequencedEvent sell = sequencer.sequenceCreateOrder(
                2, Direction.SELL, new BigDecimal("60000"), new BigDecimal("1"));
        // 买单：买家出 61000 买 1 BTC
        SequencedEvent buy = sequencer.sequenceCreateOrder(
                3, Direction.BUY, new BigDecimal("61000"), new BigDecimal("1"));
        // 四笔事件全部落库
        for (SequencedEvent event : List.of(depositSeller, depositBuyer, sell, buy)) {
            store.save(event);
        }

        // 模拟进程重启：内存状态全部丢弃，只保留数据库里的事件表
        EventStore restartedStore = new EventStore(jdbcTemplate);
        // 重启后的定序器从库中最大序号续号
        Sequencer restartedSequencer = new Sequencer(restartedStore.maxSequenceId());
        // 断言事件表里四笔都在
        assertEquals(4, restartedStore.loadAll().size());
        assertEquals(4, restartedSequencer.getLastSequenceId());

        // 重启后新事件从 5 号继续，链条不断
        SequencedEvent next = restartedSequencer.sequenceDeposit(
                2, AssetType.USD, new BigDecimal("5"));
        // 断言新事件序号为 5
        assertEquals(5, next.sequenceId());
        assertEquals(4, next.previousId());
        // 新事件落库
        restartedStore.save(next);
        // 断言库中最大序号更新为 5
        assertEquals(5, restartedStore.maxSequenceId());
    }
}
