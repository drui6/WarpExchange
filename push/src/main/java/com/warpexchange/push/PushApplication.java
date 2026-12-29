package com.warpexchange.push;

// Spring Boot 启动与自动配置
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 推送系统独立进程入口：维持 WebSocket 长连接，
 * 订阅 Redis 行情频道广播给浏览器。
 */
@SpringBootApplication
public class PushApplication {

    /**
     * 应用启动入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(PushApplication.class, args);
    }
}
