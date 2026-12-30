package com.warpexchange.push;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Redis 连接工厂与消息接口：替身化后验证回调转换与容器装配
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

// UTF-8 字符集：构造频道消息字节
import java.nio.charset.StandardCharsets;

// 断言：同一实例
import static org.junit.jupiter.api.Assertions.assertSame;
// Mockito：模拟推送处理器、连接工厂与消息
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redis 订阅配置测试：验证频道消息按 UTF-8 还原后转发给推送处理器，
 * 以及监听容器装配了传入的连接工厂。
 */
class RedisSubscriptionConfigTest {

    /** 频道消息回调把字节还原成 JSON 字符串后交给推送处理器广播。 */
    @Test
    void onMarketUpdatedShouldBroadcastUtf8JsonToHandler() {
        MarketWebSocketHandler handler = mock(MarketWebSocketHandler.class);
        Message message = mock(Message.class);
        // 准备快照 JSON 字符串
        String snapshot = "{\"type\":\"market\",\"lastPrice\":\"60000\"}";
        // 消息体返回 UTF-8 字节
        when(message.getBody()).thenReturn(snapshot.getBytes(StandardCharsets.UTF_8));

        // 拿到频道消息回调
        MessageListener listener = RedisSubscriptionConfig.onMarketUpdated(handler);
        // 触发回调
        listener.onMessage(message, null);

        // 断言处理器收到原样的快照字符串
        verify(handler).broadcast(snapshot);
    }

    /** 监听容器 Bean 使用传入的连接工厂，便于容器启动后建立订阅连接。 */
    @Test
    void containerShouldUseProvidedConnectionFactory() {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        // 推送处理器用替身
        MarketWebSocketHandler handler = mock(MarketWebSocketHandler.class);

        // 用替身连接工厂构造监听容器
        RedisMessageListenerContainer container = new RedisSubscriptionConfig()
                .redisMessageListenerContainer(connectionFactory, handler);

        // 断言容器使用了传入的连接工厂
        assertSame(connectionFactory, container.getConnectionFactory());
    }
}
