-- 定序事件表：全系统账本源头，金额用 DECIMAL 精确存储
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
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
