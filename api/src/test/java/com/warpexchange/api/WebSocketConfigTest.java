package com.warpexchange.api;

// 引擎门面与行情服务：构造推送处理器所需的依赖
import com.warpexchange.engine.TradingEngine;
import com.warpexchange.quotation.QuotationService;
// JUnit 测试注解
import org.junit.jupiter.api.Test;
// WebSocket 端点注册表与注册结果
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

// Mockito：模拟注册表，验证端点路径和来源限制
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * WebSocket 配置测试：验证端点路径与允许来源和 CORS 保持一致。
 */
class WebSocketConfigTest {

    /** 端点注册到 /ws/market，且只允许 UI 来源 http://localhost:8080。 */
    @Test
    void registerWebSocketHandlersShouldBindMarketEndpointAndAllowedOrigin() {
        MarketWebSocketHandler handler =
                new MarketWebSocketHandler(new TradingEngine(), new QuotationService());
        WebSocketHandlerRegistry registry = mock(WebSocketHandlerRegistry.class);
        WebSocketHandlerRegistration registration = mock(WebSocketHandlerRegistration.class);
        when(registry.addHandler(handler, "/ws/market")).thenReturn(registration);
        when(registration.setAllowedOrigins("http://localhost:8080")).thenReturn(registration);

        new WebSocketConfig(handler).registerWebSocketHandlers(registry);

        verify(registry).addHandler(handler, "/ws/market");
        verify(registration).setAllowedOrigins("http://localhost:8080");
    }
}
