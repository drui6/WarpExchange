package com.warpexchange.api;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring Boot 测试与自动装配 MockMvc
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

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
        mockMvc.perform(get("/api/orderbook")
                        .header("Origin", "http://localhost:8080"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8080"));
    }
}
