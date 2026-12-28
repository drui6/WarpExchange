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

// 断言：相等 / 为真
import static org.junit.jupiter.api.Assertions.assertEquals;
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
        assertEquals(8080, serverPort);
    }

    /** 静态交易页面 index.html 存在且指向 API 8081 地址。 */
    @Test
    void staticIndexHtmlShouldBePackaged() throws Exception {
        ClassPathResource page = new ClassPathResource("static/index.html");
        assertTrue(page.exists());
        String html = page.getContentAsString(StandardCharsets.UTF_8);
        assertTrue(html.contains("Warp Exchange"));
        assertTrue(html.contains("http://localhost:8081/api"));
    }
}
