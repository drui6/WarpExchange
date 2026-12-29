-- 测试用建表脚本（H2 MySQL 兼容模式）：结构与主 schema.sql 一致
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
