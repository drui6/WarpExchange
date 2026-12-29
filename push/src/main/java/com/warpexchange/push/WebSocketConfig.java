package com.warpexchange.push;

// Spring 配置注解：声明这是一个配置类
import org.springframework.context.annotation.Configuration;
// 开启 WebSocket 支持，让 WebSocketHandlerMapping 生效
import org.springframework.web.socket.config.annotation.EnableWebSocket;
// WebSocket 配置接口：注册端点
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
// 端点注册表：绑定路径、处理器与来源限制
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 端点注册：ws://localhost:8084/ws/market
 * 只放行 UI 来源（8080 生产静态页、5173 Vite 开发服务器），和 API 的 CORS 配置保持一致。
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    /** 行情推送处理器：端点背后的实际处理逻辑。 */
    private final MarketWebSocketHandler marketHandler;

    /**
     * 创建 WebSocket 配置。
     *
     * @param marketHandler 行情推送处理器
     */
    public WebSocketConfig(MarketWebSocketHandler marketHandler) {
        this.marketHandler = marketHandler;
    }

    /**
     * 注册行情推送端点，仅允许 UI 页面来源连接。
     *
     * @param registry 端点注册表
     */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(marketHandler, "/ws/market")
                .setAllowedOrigins("http://localhost:8080", "http://localhost:5173");
    }
}
