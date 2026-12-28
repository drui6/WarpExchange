package com.warpexchange.api;

// JdbcTemplate：测试中直接操作内存数据库
import org.springframework.jdbc.core.JdbcTemplate;
// DriverManagerDataSource：不依赖连接池的简单数据源
import org.springframework.jdbc.datasource.DriverManagerDataSource;

// UUID：为每个测试生成独立的 H2 内存库名，互不干扰
import java.util.UUID;

/**
 * 测试用内存数据库：每个测试实例独占一个 H2 库（MySQL 兼容模式），
 * 建好 users 表并把自增起始值设为 2，与生产 schema.sql 的约定保持一致。
 */
final class TestDatabase {

    /** 工具类不允许实例化。 */
    private TestDatabase() {
    }

    /**
     * 创建一个全新的内存库并建好 users 表。
     *
     * @return 指向该内存库的 JdbcTemplate
     */
    static JdbcTemplate newJdbcTemplate() {
        String dbName = "warp_test_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName
                        + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.execute("""
                CREATE TABLE users (
                    id BIGINT NOT NULL AUTO_INCREMENT,
                    email VARCHAR(255) NOT NULL,
                    password_hash VARCHAR(100) NOT NULL,
                    created_at BIGINT NOT NULL,
                    PRIMARY KEY (id),
                    CONSTRAINT uk_users_email UNIQUE (email)
                )""");
        // 1 号留给负债账户，用户 ID 从 2 开始
        jdbcTemplate.execute("ALTER TABLE users ALTER COLUMN id RESTART WITH 2");
        // 定序事件表：结构与主 schema.sql 一致，供 EventStore 与重放测试使用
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
