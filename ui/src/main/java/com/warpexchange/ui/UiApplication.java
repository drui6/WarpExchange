package com.warpexchange.ui;

// Spring Boot 启动与自动配置
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * UI 系统入口：只提供静态页面，交易请求由页面 JS 直接调 API。
 */
@SpringBootApplication
public class UiApplication {

    /**
     * 应用启动入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(UiApplication.class, args);
    }
}
