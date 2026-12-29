package com.warpexchange.api;

// 被测试的 Bean 类型
import com.warpexchange.sequencer.Sequencer;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring 测试与依赖注入、配置读取
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

// 断言：相等 / 为假 / 非空 / 同一实例
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * API 骨架测试：验证应用上下文能启动，定序器、行情推送等 Bean 以单例注册，
 * 且不含本地交易引擎与本地行情计算。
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

    /** 定序器、用户服务、事件组件、引擎客户端与推送处理器应作为单例 Bean 存在。 */
    @Test
    void contextShouldExposeCoreBeansAsSingletonsWithoutLocalEngine() {
        Sequencer sequencer = context.getBean(Sequencer.class);
        UserService userService = context.getBean(UserService.class);
        EventStore eventStore = context.getBean(EventStore.class);
        EventProducer eventProducer = context.getBean(EventProducer.class);
        EngineClient engineClient = context.getBean(EngineClient.class);
        MarketWebSocketHandler marketHandler = context.getBean(MarketWebSocketHandler.class);

        assertNotNull(sequencer);
        assertNotNull(userService);
        assertNotNull(eventStore);
        assertNotNull(eventProducer);
        assertNotNull(engineClient);
        assertNotNull(marketHandler);
        assertSame(sequencer, context.getBean(Sequencer.class));
        assertSame(userService, context.getBean(UserService.class));
        assertSame(eventStore, context.getBean(EventStore.class));
        assertSame(eventProducer, context.getBean(EventProducer.class));
        assertSame(engineClient, context.getBean(EngineClient.class));
        assertSame(marketHandler, context.getBean(MarketWebSocketHandler.class));
        // API 进程内不再有本地交易引擎 Bean，也不再有本地行情服务 Bean
        assertFalse(context.containsBean("tradingEngine"));
        assertFalse(context.containsBean("quotationService"));
        assertFalse(context.containsBean("tradeEventConsumer"));
        // 测试环境关闭了 Redis 监听容器（warp.market.subscription.enabled=false），不依赖本机 Redis
        assertFalse(context.containsBean("redisMessageListenerContainer"));
    }

    /** application.yml 中的应用名和端口配置正确。 */
    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-api", applicationName);
        assertEquals(8081, serverPort);
    }
}
