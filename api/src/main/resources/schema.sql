-- 用户表：自增从 2 开始，1 号留给负债账户
-- 邮箱唯一索引是防重复注册的最后一道闸，并发下也只有一个能成功
CREATE TABLE IF NOT EXISTS users (
    id BIGINT NOT NULL AUTO_INCREMENT,
    email VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    created_at BIGINT NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_users_email (email)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 AUTO_INCREMENT=2;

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
