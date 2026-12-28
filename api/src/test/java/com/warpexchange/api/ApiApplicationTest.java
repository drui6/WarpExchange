package com.warpexchange.api;

// 被测试的三个 Bean 类型
import com.warpexchange.engine.TradingEngine;
import com.warpexchange.quotation.QuotationService;
import com.warpexchange.sequencer.Sequencer;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring 测试与依赖注入、配置读取
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

// 断言：相等 / 非空 / 同一实例
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * API 骨架测试：验证应用上下文能启动，定序器和引擎以单例 Bean 注册，配置项正确。
 */
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ApiApplicationTest {

    /** Spring 应用上下文，用来取 Bean。 */
    @Autowired
    private ApplicationContext context;

    /** 配置项 spring.application.name。 */
    @Value("${spring.application.name}")
    private String applicationName;

    /** 配置项 server.port。 */
    @Value("${server.port}")
    private int serverPort;

    /** 定序器、交易引擎、行情服务和用户服务应作为单例 Bean 存在于上下文中。 */
    @Test
    void contextShouldExposeSequencerAndEngineAsSingletons() {
        Sequencer sequencer = context.getBean(Sequencer.class);
        TradingEngine engine = context.getBean(TradingEngine.class);
        QuotationService quotationService = context.getBean(QuotationService.class);
        UserService userService = context.getBean(UserService.class);
        EventStore eventStore = context.getBean(EventStore.class);
        EventProducer eventProducer = context.getBean(EventProducer.class);

        assertNotNull(sequencer);
        assertNotNull(engine);
        assertNotNull(quotationService);
        assertNotNull(userService);
        assertNotNull(eventStore);
        assertNotNull(eventProducer);
        assertSame(sequencer, context.getBean(Sequencer.class));
        assertSame(engine, context.getBean(TradingEngine.class));
        assertSame(quotationService, context.getBean(QuotationService.class));
        assertSame(userService, context.getBean(UserService.class));
        assertSame(eventStore, context.getBean(EventStore.class));
        assertSame(eventProducer, context.getBean(EventProducer.class));
    }

    /** application.yml 中的应用名和端口配置正确。 */
    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-api", applicationName);
        assertEquals(8081, serverPort);
    }
}
