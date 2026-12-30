package com.warpexchange.ui;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring 测试注解与配置读取
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
// 类路径资源读取：验证静态页面存在
import org.springframework.core.io.ClassPathResource;
// 字符集：读取静态页面时指定 UTF-8，避免中文乱码
import java.nio.charset.StandardCharsets;

// 断言：相等 / 为真 / 为假
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UI 骨架测试：验证应用上下文能启动，应用名和端口配置正确。
 */
@SpringBootTest(classes = UiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class UiApplicationTest {

    /** 配置项 spring.application.name。 */
    @Value("${spring.application.name}")
    private String applicationName;

    /** 配置项 server.port。 */
    @Value("${server.port}")
    private int serverPort;

    /** application.yml 中的应用名和端口配置正确。 */
    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-ui", applicationName);
        // 端口固定为 8080
        assertEquals(8080, serverPort);
    }

    /** 静态交易页面 index.html 存在，指向 API 8081 和推送进程 8084 的行情 WebSocket，行情不再走 HTTP 轮询。 */
    @Test
    void staticIndexHtmlShouldBePackaged() throws Exception {
        ClassPathResource page = new ClassPathResource("static/index.html");
        // 断言静态页面存在
        assertTrue(page.exists());
        // 按 UTF-8 读取页面内容
        String html = page.getContentAsString(StandardCharsets.UTF_8);
        // 断言页面标题正确
        assertTrue(html.contains("Warp Exchange"));
        assertTrue(html.contains("http://localhost:8081/api"));
        // 行情改走 WebSocket 推送：连接地址、周期切换本地重绘、refreshAll 里不再调 refreshMarket
        assertTrue(html.contains("ws://localhost:8084/ws/market"));
        assertFalse(html.contains("ws://localhost:8081/ws/market"));
        assertTrue(html.contains("if (lastSnapshot) renderSnapshot(lastSnapshot)"));
        assertFalse(html.contains("refreshMarket();"));
        // 写请求改为异步受理：不再引用旧的 success / matches 字段
        assertTrue(html.contains("下单已受理，等待引擎处理"));
        assertFalse(html.contains("data.success"));
        assertFalse(html.contains("data.matches"));
    }
}
