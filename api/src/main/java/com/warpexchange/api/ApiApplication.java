package com.warpexchange.api;

// Spring Boot 启动与自动配置
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * API 系统入口：用户注册登录、下单撤单、查资产盘口的 HTTP 接口。
 *
 * <p>API 进程内不持有交易引擎、定序器与事件表：写请求走 校验 → 转发定序进程
 * （发号 → 事件落库 → 发 Kafka），由独立引擎进程消费并维护账本；
 * 查询资产、订单、盘口走 EngineClient 问独立引擎；
 * 行情快照由 quotation 进程计算并写入 Redis，API 只读快照，
 * WebSocket 推送由独立 push 进程负责。
 *
 * <p>登录态在 Redis，API 重启不掉线。
 */
@SpringBootApplication
public class ApiApplication {

    /**
     * 应用启动入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
