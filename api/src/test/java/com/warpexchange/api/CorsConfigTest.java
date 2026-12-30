package com.warpexchange.api;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring Boot 测试、自动装配 MockMvc 与 Bean 替身
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

// 列表接口：构造空盘口替身
import java.util.List;

// Mockito：引擎客户端替身返回空盘口
import static org.mockito.Mockito.when;
// MockMvc 请求构造与响应头/状态断言
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 跨域配置测试：验证只放行本机 UI 来源（8080）的跨域请求，其他来源被拒。
 */
@SpringBootTest
@AutoConfigureMockMvc
class CorsConfigTest {

    /** 模拟 HTTP 请求的 MockMvc（走完整 Spring MVC 配置，包含 CORS 规则）。 */
    @Autowired
    private MockMvc mockMvc;

    /** 引擎查询客户端替身：盘口接口不连真实引擎进程。 */
    @MockBean
    private EngineClient engineClient;

    /** 预检请求：来自 http://localhost:8080 的 POST 被放行并回 CORS 响应头。 */
    @Test
    void preflightFromUiOriginShouldBeAllowed() throws Exception {
        mockMvc.perform(options("/api/orders")
                        .header("Origin", "http://localhost:8080")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8080"));
    }

    /** 预检请求：其他来源被拒（403），响应不带放行头。 */
    @Test
    void preflightFromOtherOriginShouldBeRejected() throws Exception {
        mockMvc.perform(options("/api/orders")
                        .header("Origin", "http://evil.example.com")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    /** 非 /api 路径不受跨域规则影响，公开盘口接口对本机 UI 来源返回放行头。 */
    @Test
    void actualRequestFromUiOriginShouldCarryCorsHeader() throws Exception {
        when(engineClient.orderBook()).thenReturn(new ApiController.OrderBookView(
                List.of(), List.of()));
        // 发起实际 GET 请求，应带放行头
        mockMvc.perform(get("/api/orderbook")
                        .header("Origin", "http://localhost:8080"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8080"));
    }
}
