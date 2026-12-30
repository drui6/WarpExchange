package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 事件类型枚举与定序事件格式
import com.warpexchange.common.event.EventType;
import com.warpexchange.common.event.SequencedEvent;
// JdbcTemplate：读取事件表，Spring 组件注解：注册为容器 Bean
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// 事件列表：按序号升序存放重放用的历史事件
import java.util.List;

/**
 * 引擎状态：独立进程里的 TradingEngine 实例。
 *
 * <p>构造时从数据库重放全部历史事件恢复账本与订单簿，
 * 之后 Kafka 新事件逐个喂进来。重放与实时处理走同一入口
 * processEvent，保证恢复结果与实时结果一致。
 */
@Component
public class EngineState {

    /** 交易引擎实例：进程内唯一的账本与订单簿状态。 */
    private final TradingEngine tradingEngine = new TradingEngine();

    /**
     * 创建引擎状态并从数据库重放全部历史事件。
     *
     * @param jdbcTemplate JDBC 模板，用于按序号升序读出 sequenced_events 表
     */
    public EngineState(JdbcTemplate jdbcTemplate) {
        List<SequencedEvent> events = jdbcTemplate.query("""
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
        // 与实时消费走同一入口，保证重放结果一致
        events.forEach(tradingEngine::processEvent);
        // 启动日志：重放事件数、最后序号与对账结果
        System.out.println("引擎重放完成，事件数=" + events.size()
                + "，最后序号=" + tradingEngine.getLastProcessedSequenceId()
                + "，对账=" + tradingEngine.checkTotalZero());
    }

    /**
     * 取进程内的交易引擎实例。
     *
     * @return 已完成重放的交易引擎
     */
    public TradingEngine engine() {
        return tradingEngine;
    }
}
