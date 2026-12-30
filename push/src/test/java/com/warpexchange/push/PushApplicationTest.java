package com.warpexchange.push;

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
 * 推送进程骨架测试：验证应用上下文能启动，推送处理器与 WebSocket 配置以单例注册，
 * 测试环境关闭了依赖本机 Redis 的频道监听容器。
 */
@SpringBootTest(classes = PushApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PushApplicationTest {

    /** Spring 应用上下文，用来取 Bean。 */
    @Autowired
    private ApplicationContext context;

    /** 配置项 spring.application.name。 */
    @Value("${spring.application.name}")
    private String applicationName;

    /** 配置项 server.port。 */
    @Value("${server.port}")
    private int serverPort;

    /** 推送处理器与 WebSocket 配置应作为单例 Bean 存在。 */
    @Test
    void contextShouldExposePushBeansAsSingletons() {
        MarketWebSocketHandler marketHandler = context.getBean(MarketWebSocketHandler.class);
        // 从容器取出 WebSocket 配置
        WebSocketConfig webSocketConfig = context.getBean(WebSocketConfig.class);

        // 两个 Bean 都非空
        assertNotNull(marketHandler);
        assertNotNull(webSocketConfig);
        assertSame(marketHandler, context.getBean(MarketWebSocketHandler.class));
        assertSame(webSocketConfig, context.getBean(WebSocketConfig.class));
        // 测试环境关闭了 Redis 监听容器（warp.market.subscription.enabled=false），不依赖本机 Redis
        assertFalse(context.containsBean("redisMessageListenerContainer"));
    }

    /** application.yml 中的应用名和端口配置正确。 */
    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-push", applicationName);
        // 端口固定为 8084
        assertEquals(8084, serverPort);
    }
}
