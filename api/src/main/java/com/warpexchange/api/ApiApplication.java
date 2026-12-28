package com.warpexchange.api;

// 定序事件格式：启动重放时读取
import com.warpexchange.common.event.SequencedEvent;
// 引擎门面与定序器：作为单例 Bean 注册
import com.warpexchange.engine.TradingEngine;
// 行情服务：聚合 K 线
import com.warpexchange.quotation.QuotationService;
import com.warpexchange.sequencer.Sequencer;
// Spring Boot 启动与自动配置、Bean 声明
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * API 系统入口：用户注册登录、下单撤单、查资产盘口的 HTTP 接口。
 *
 * <p>目前定序器、交易引擎与 Kafka 生产者以 Bean 形式同进程直连，
 * 请求流程是 校验 → 定序发号 → 事件落库 → 同步发 Kafka → 引擎处理事件。
 * 以后把引擎拆成独立服务时，直接消费 Kafka 的 sequenced-events 主题即可，
 * 这里的 Controller 代码不用改。
 *
 * <p>事件落库后，定序器和引擎都支持重启恢复：
 * 定序器从事件表最大序号续号，引擎启动时重放全部历史事件
 * 重建资产、订单与 K 线，内存状态丢了也不怕。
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

    /**
     * 交易引擎：创建时重放全部历史事件，恢复资产、订单与行情。
     *
     * @param eventStore       事件存储，提供按序号升序的历史事件
     * @param quotationService 行情服务，重放成交时同步喂 Tick 重建 K 线
     * @return 恢复好状态的交易引擎单例
     */
    @Bean
    public TradingEngine tradingEngine(EventStore eventStore,
                                       QuotationService quotationService) {
        TradingEngine engine = new TradingEngine();
        for (SequencedEvent event : eventStore.loadAll()) {
            TradingEngine.ProcessResult result = engine.processEvent(event);
            // 重放成交也要喂行情，K 线才能和重启前一致
            result.matches().forEach(match -> quotationService.onTick(
                    new QuotationService.Tick(match.price(), match.quantity(),
                            event.createdAt())));
        }
        return engine;
    }

    /** 行情服务单例：聚合 K 线。 */
    @Bean
    public QuotationService quotationService() {
        return new QuotationService();
    }
}
