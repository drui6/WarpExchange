package com.warpexchange.push;

// Spring Bean 声明与配置类注解
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
// Redis 连接工厂：监听容器用它建立订阅连接
import org.springframework.data.redis.connection.RedisConnectionFactory;
// Redis 频道主题：订阅 market-updated 频道
import org.springframework.data.redis.listener.ChannelTopic;
// Redis 消息监听接口与容器：后台线程监听频道并回调
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

// 字符集：把频道消息字节按 UTF-8 还原成 JSON 字符串
import java.nio.charset.StandardCharsets;

/**
 * Redis 订阅配置：监听 market-updated 频道，
 * quotation 发布新快照时转发给所有 WebSocket 连接。
 */
@Configuration
public class RedisSubscriptionConfig {

    /**
     * 创建 Redis 消息监听容器并订阅行情更新频道。
     *
     * <p>测试环境通过 warp.market.subscription.enabled=false 关闭，
     * 避免单元测试依赖本机 Redis。
     *
     * @param connectionFactory Redis 连接工厂
     * @param marketHandler     行情推送处理器
     * @return 已配置监听的容器
     */
    @Bean
    @ConditionalOnProperty(name = "warp.market.subscription.enabled",
            havingValue = "true", matchIfMissing = true)
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            MarketWebSocketHandler marketHandler) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        // 设置 Redis 连接工厂
        container.setConnectionFactory(connectionFactory);
        // 订阅 market-updated 频道并注册回调
        container.addMessageListener(onMarketUpdated(marketHandler),
                new ChannelTopic(MarketWebSocketHandler.CHANNEL));
        // 返回配置好的监听容器
        return container;
    }

    /**
     * 频道消息回调：quotation 发布的快照字节按 UTF-8 还原后交给推送处理器广播。
     *
     * @param marketHandler 行情推送处理器
     * @return 频道消息监听器
     */
    static MessageListener onMarketUpdated(MarketWebSocketHandler marketHandler) {
        return (message, pattern) -> marketHandler.broadcast(
                new String(message.getBody(), StandardCharsets.UTF_8));
    }
}
