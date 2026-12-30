package com.warpexchange.api;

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
 * API 骨架测试：验证应用上下文能启动，定序客户端、用户服务、引擎客户端等 Bean 以单例注册，
 * 且不含本地定序器、事件表、本地交易引擎、本地行情计算与 WebSocket 推送。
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

    /** 定序客户端、用户服务与引擎客户端应作为单例 Bean 存在。 */
    @Test
    void contextShouldExposeCoreBeansAsSingletonsWithoutLocalEngine() {
        SequencerClient sequencerClient = context.getBean(SequencerClient.class);
        // 从容器取出用户服务
        UserService userService = context.getBean(UserService.class);
        // 从容器取出引擎查询客户端
        EngineClient engineClient = context.getBean(EngineClient.class);

        // 三个核心 Bean 都非空
        assertNotNull(sequencerClient);
        assertNotNull(userService);
        assertNotNull(engineClient);
        assertSame(sequencerClient, context.getBean(SequencerClient.class));
        assertSame(userService, context.getBean(UserService.class));
        assertSame(engineClient, context.getBean(EngineClient.class));
        // API 进程内不再有定序器、事件表、事件生产者、本地交易引擎、本地行情服务与 WebSocket 推送 Bean
        assertFalse(context.containsBean("sequencer"));
        assertFalse(context.containsBean("eventStore"));
        assertFalse(context.containsBean("eventProducer"));
        assertFalse(context.containsBean("tradingEngine"));
        assertFalse(context.containsBean("quotationService"));
        assertFalse(context.containsBean("tradeEventConsumer"));
        assertFalse(context.containsBean("marketWebSocketHandler"));
        assertFalse(context.containsBean("redisMessageListenerContainer"));
    }

    /** application.yml 中的应用名和端口配置正确。 */
    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-api", applicationName);
        // 端口固定为 8081
        assertEquals(8081, serverPort);
    }
}
