package com.warpexchange.push;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// WebSocket 端点注册表与注册结果
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

// 并发 Map：构造推送处理器的 Redis 替身
import java.util.concurrent.ConcurrentHashMap;

// Mockito：模拟注册表，验证端点路径和来源限制
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * WebSocket 配置测试：验证端点路径与允许来源和 CORS 保持一致。
 */
class WebSocketConfigTest {

    /** 端点注册到 /ws/market，且允许生产静态页与 Vite 开发服务器两个 UI 来源。 */
    @Test
    void registerWebSocketHandlersShouldBindMarketEndpointAndAllowedOrigin() {
        MarketWebSocketHandler handler = new MarketWebSocketHandler(
                TestRedis.newTemplate(new ConcurrentHashMap<>()));
        WebSocketHandlerRegistry registry = mock(WebSocketHandlerRegistry.class);
        WebSocketHandlerRegistration registration = mock(WebSocketHandlerRegistration.class);
        when(registry.addHandler(handler, "/ws/market")).thenReturn(registration);
        when(registration.setAllowedOrigins("http://localhost:8080", "http://localhost:5173"))
                .thenReturn(registration);

        new WebSocketConfig(handler).registerWebSocketHandlers(registry);

        verify(registry).addHandler(handler, "/ws/market");
        verify(registration).setAllowedOrigins("http://localhost:8080", "http://localhost:5173");
    }
}
