package com.warpexchange.engine;

// 公共模型：资产类型、买卖方向、资产实体
import com.warpexchange.common.AssetEntity;
import com.warpexchange.common.AssetType;
import com.warpexchange.common.Direction;
// 定序事件格式
import com.warpexchange.common.event.SequencedEvent;
// JUnit 测试注解
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
// JdbcTemplate：操作 H2 内存库
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// 金额类型
import java.math.BigDecimal;

// 断言：相等 / 为空 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 引擎状态测试：构造时从数据库重放全部历史事件，恢复账本与订单簿。
 */
class EngineStateTest {

    /** 每个测试独立的 H2 内存库。 */
    private JdbcTemplate jdbcTemplate;

    /** 准备 H2 内存库与 sequenced_events 表，结构与 MySQL 一致。 */
    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        // 使用 H2 内存数据库驱动
        dataSource.setDriverClassName("org.h2.Driver");
        // 固定库名，MySQL 兼容模式
        dataSource.setUrl("jdbc:h2:mem:engine_state_test;MODE=MySQL;DB_CLOSE_DELAY=-1");
        // H2 默认账号
        dataSource.setUsername("sa");
        // H2 空密码
        dataSource.setPassword("");
        // 构造 JdbcTemplate 操作内存库
        jdbcTemplate = new JdbcTemplate(dataSource);
        // 建与 MySQL 同结构的 sequenced_events 事件表
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS sequenced_events (
                    sequence_id BIGINT NOT NULL,
                    previous_id BIGINT NOT NULL,
                    created_at BIGINT NOT NULL,
                    type VARCHAR(32) NOT NULL,
                    user_id BIGINT NOT NULL,
                    order_id BIGINT NULL,
                    direction VARCHAR(8) NULL,
                    price DECIMAL(36, 18) NULL,
                    quantity DECIMAL(36, 18) NULL,
                    asset_type VARCHAR(8) NULL,
                    amount DECIMAL(36, 18) NULL,
                    PRIMARY KEY (sequence_id)
                )
                """);
        jdbcTemplate.execute("DELETE FROM sequenced_events");
    }

    /** 写入一条事件到内存库，模拟 API 的事件落库。 */
    private void insert(SequencedEvent event) {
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

    /** 构造 EngineState 时重放全部事件，资产、挂单和最后序号都恢复。 */
    @Test
    void shouldReplayAllEventsOnConstruction() {
        insert(SequencedEvent.deposit(1, 0, 1000L, 2, AssetType.USD,
                new BigDecimal("100000")));
        insert(SequencedEvent.deposit(2, 1, 1001L, 3, AssetType.BTC,
                new BigDecimal("1")));
        insert(SequencedEvent.createOrder(3, 2, 1002L, 3, Direction.SELL,
                new BigDecimal("60000"), new BigDecimal("1")));
        insert(SequencedEvent.createOrder(4, 3, 1003L, 2, Direction.BUY,
                new BigDecimal("60000"), new BigDecimal("1")));
        // 再挂一笔未成交买单，验证盘口恢复
        insert(SequencedEvent.createOrder(5, 4, 1004L, 2, Direction.BUY,
                new BigDecimal("50000"), new BigDecimal("0.5")));

        EngineState state = new EngineState(jdbcTemplate);
        TradingEngine engine = state.engine();

        assertEquals(5, engine.getLastProcessedSequenceId());
        assertTrue(engine.checkTotalZero());
        // 买家充 100000，花 60000 买到 1 BTC，剩 40000 中冻结 25000 挂 50000×0.5
        AssetEntity buyerUsd = engine.getAssets(2).get(AssetType.USD);
        AssetEntity buyerBtc = engine.getAssets(2).get(AssetType.BTC);
        assertNotNull(buyerUsd);
        assertEquals(0, new BigDecimal("15000").compareTo(buyerUsd.getAvailable()));
        assertEquals(0, new BigDecimal("25000").compareTo(buyerUsd.getFrozen()));
        assertEquals(0, new BigDecimal("1").compareTo(buyerBtc.getAvailable()));
        assertEquals(1, engine.getBuyBook().size());
        assertEquals(0, new BigDecimal("50000")
                .compareTo(engine.getBuyBook().get(0).getPrice()));
        assertEquals(1, engine.getOrders(2).size());
    }

    /** 空表时引擎序号为 0，对账通过。 */
    @Test
    void shouldStartFromZeroWhenEventTableEmpty() {
        EngineState state = new EngineState(jdbcTemplate);

        assertEquals(0, state.engine().getLastProcessedSequenceId());
        assertTrue(state.engine().checkTotalZero());
    }
}
