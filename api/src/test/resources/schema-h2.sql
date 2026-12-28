-- 测试用建表脚本（H2 MySQL 兼容模式）：结构与主 schema.sql 一致，自增从 2 开始
CREATE TABLE IF NOT EXISTS users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    email VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_users_email UNIQUE (email)
);

ALTER TABLE users ALTER COLUMN id RESTART WITH 2;

-- 定序事件表（H2 MySQL 兼容模式）：结构与主 schema.sql 一致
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
);
