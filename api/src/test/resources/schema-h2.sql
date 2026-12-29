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
