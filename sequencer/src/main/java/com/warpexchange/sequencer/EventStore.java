package com.warpexchange.sequencer;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 事件类型枚举与定序事件格式
import com.warpexchange.common.event.EventType;
import com.warpexchange.common.event.SequencedEvent;
// JdbcTemplate：执行事件表的插入与查询
import org.springframework.jdbc.core.JdbcTemplate;
// Spring 组件注解：注册为容器 Bean
import org.springframework.stereotype.Component;

// 金额类型：对应 DECIMAL(36, 18) 字段
import java.math.BigDecimal;
// 列表接口：接收按序号排好的全部事件
import java.util.List;

/**
 * 事件存储：定序事件落 MySQL，启动时全量读出重放。
 *
 * <p>事件表是全系统的账本源头：资产、订单、K 线都是
 * 重放事件算出来的派生状态。只要事件表在，
 * 任何内存状态丢了都能重建。
 */
@Component
public class EventStore {

    /** JDBC 模板：读写 sequenced_events 事件表。 */
    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建事件存储。
     *
     * @param jdbcTemplate JDBC 模板
     */
    public EventStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 保存一个定序事件。主键是 sequenceId，重复保存会抛异常。
     *
     * @param event 定序事件
     */
    public void save(SequencedEvent event) {
        jdbcTemplate.update("""
                INSERT INTO sequenced_events
                (sequence_id, previous_id, created_at, type, user_id, order_id,
                direction, price, quantity, asset_type, amount)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                event.sequenceId(), event.previousId(), event.createdAt(),
                event.type().name(), event.userId(), event.orderId(),
                event.direction() == null ? null : event.direction().name(),
                event.price(), event.quantity(),
                event.assetType() == null ? null : event.assetType().name(),
                event.amount());
    }

    /**
     * 按序号升序读出全部事件，供启动重放。
     *
     * @return 按 sequenceId 升序排列的全部事件
     */
    public List<SequencedEvent> loadAll() {
        return jdbcTemplate.query("""
                SELECT sequence_id, previous_id, created_at, type, user_id, order_id,
                direction, price, quantity, asset_type, amount
                FROM sequenced_events ORDER BY sequence_id ASC
                """, (rs, rowNum) -> new SequencedEvent(
                rs.getLong("sequence_id"),
                rs.getLong("previous_id"),
                rs.getLong("created_at"),
                EventType.valueOf(rs.getString("type")),
                rs.getLong("user_id"),
                rs.getObject("order_id", Long.class),
                rs.getString("direction") == null ? null
                        : Direction.valueOf(rs.getString("direction")),
                rs.getBigDecimal("price"),
                rs.getBigDecimal("quantity"),
                rs.getString("asset_type") == null ? null
                        : AssetType.valueOf(rs.getString("asset_type")),
                rs.getBigDecimal("amount")));
    }

    /**
     * 已落库的最大序号，定序器重启后从这里续号。
     *
     * @return 最大 sequenceId，事件表为空时为 0
     */
    public long maxSequenceId() {
        Long max = jdbcTemplate.queryForObject(
                "SELECT MAX(sequence_id) FROM sequenced_events", Long.class);
        // 事件表为空时返回 0，定序器从 1 开始续号
        return max == null ? 0L : max;
    }
}
