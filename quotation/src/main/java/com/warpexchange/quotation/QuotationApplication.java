package com.warpexchange.quotation;

// Spring Boot 启动与自动配置、Bean 声明
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 行情系统独立进程入口：消费成交、聚合 K 线、发布快照。
 *
 * <p>行情是派生状态：重启时靠随机消费组从头重放 trade-events
 * 重建 K 线，再把完整快照写进 Redis 并通知推送系统。
 */
@SpringBootApplication
public class QuotationApplication {

    /**
     * 应用启动入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(QuotationApplication.class, args);
    }

    /** 行情服务单例：按成交 Tick 聚合四种周期 K 线。 */
    @Bean
    public QuotationService quotationService() {
        return new QuotationService();
    }
}
