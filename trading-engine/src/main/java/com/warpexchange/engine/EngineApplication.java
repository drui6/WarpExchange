package com.warpexchange.engine;

// Spring Boot 启动与自动配置注解
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 交易引擎独立进程入口。
 *
 * <p>无 Web 端口，只消费 Kafka 事件维护账本与订单簿。
 */
@SpringBootApplication
public class EngineApplication {

    /**
     * 应用启动入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(EngineApplication.class, args);
    }
}
