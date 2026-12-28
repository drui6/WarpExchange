package com.warpexchange.api;

// 行情服务：聚合 K 线
import com.warpexchange.quotation.QuotationService;
// 定序器：作为单例 Bean 注册
import com.warpexchange.sequencer.Sequencer;
// Spring Boot 启动与自动配置、Bean 声明
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * API 系统入口：用户注册登录、下单撤单、查资产盘口的 HTTP 接口。
 *
 * <p>API 进程内不持有交易引擎：写请求走 校验 → 定序发号 → 事件落库 →
 * 同步发 Kafka sequenced-events，由独立引擎进程消费并维护账本；
 * 查询资产、订单、盘口走 EngineClient 问独立引擎，
 * 行情只吃 Kafka 的 trade-events 成交事件。
 *
 * <p>事件落库后，定序器从事件表最大序号续号；
 * 行情则从 trade-events 从头重放重建 K 线，内存状态丢了也不怕。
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

    /**
     * 定序器：重启后从已落库最大序号续号，不重号。
     *
     * @param eventStore 事件存储，用于查询已落库的最大序号
     * @return 定序器单例
     */
    @Bean
    public Sequencer sequencer(EventStore eventStore) {
        return new Sequencer(eventStore.maxSequenceId());
    }

    /** 行情服务单例：聚合 K 线。 */
    @Bean
    public QuotationService quotationService() {
        return new QuotationService();
    }
}
