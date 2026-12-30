package com.warpexchange.sequencer;

// JdbcTemplate：测试中直接操作内存数据库
import org.springframework.jdbc.core.JdbcTemplate;
// DriverManagerDataSource：不依赖连接池的简单数据源
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// UUID：为每个测试生成独立的 H2 内存库名，互不干扰
import java.util.UUID;

/**
 * 测试用内存数据库：每个测试实例独占一个 H2 库（MySQL 兼容模式），
 * 建好 sequenced_events 事件表，与生产 schema.sql 的约定保持一致。
 */
final class TestDatabase {

    /** 工具类不允许实例化。 */
    private TestDatabase() {
    }

    /**
     * 创建一个全新的内存库并建好 sequenced_events 表。
     *
     * @return 指向该内存库的 JdbcTemplate
     */
    static JdbcTemplate newJdbcTemplate() {
        String dbName = "warp_seq_test_" + UUID.randomUUID().toString().replace("-", "");
        // 构造指向独立 H2 内存库的数据源
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        // 包装成 JdbcTemplate 方便建表
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        // 定序事件表：结构与主 schema.sql 一致
        jdbcTemplate.execute("""
                CREATE TABLE sequenced_events (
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
                )""");
        return jdbcTemplate;
    }
}
