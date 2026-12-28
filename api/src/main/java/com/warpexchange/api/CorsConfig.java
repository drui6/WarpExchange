package com.warpexchange.api;

// Spring 配置注解
import org.springframework.context.annotation.Configuration;
// CORS 注册表与 MVC 配置扩展点
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨域配置：允许 UI 页面（8080）调用 API（8081）。
 *
 * <p>浏览器同源策略默认拦截跨端口请求，服务端声明放行后才通。
 * 只放行本机 UI 来源，不写星号全放行，
 * 避免任意网站拿着用户 token 调接口。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    /**
     * 注册跨域规则：仅放行本机 UI 来源的 GET/POST 请求到 /api/**。
     *
     * @param registry CORS 规则注册表
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins("http://localhost:8080")
                .allowedMethods("GET", "POST")
                .allowedHeaders("*");
    }
}
