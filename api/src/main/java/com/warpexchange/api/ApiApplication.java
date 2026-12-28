package com.warpexchange.api;

import com.warpexchange.engine.TradingEngine;
import com.warpexchange.sequencer.Sequencer;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * API 系统入口：用户注册登录、下单撤单、查资产盘口的 HTTP 接口。
 *
 * <p>现阶段定序器和交易引擎以 Bean 形式同进程直连，
 * 请求流程是 校验 → 定序发号 → 引擎处理事件，一步不省。
 * 中间件装好后，定序事件改走 Kafka 投递到独立引擎进程，
 * 这里的 Controller 代码不用改，只换投递实现。
 */
@SpringBootApplication
public class ApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }

    /** 定序器单例：全系统一个发号窗口。 */
    @Bean
    public Sequencer sequencer() {
        return new Sequencer();
    }

    /** 交易引擎单例：内存账本和订单簿都在它里面。 */
    @Bean
    public TradingEngine tradingEngine() {
        return new TradingEngine();
    }
}
