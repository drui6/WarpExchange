package com.warpexchange.ui;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring 测试注解与配置读取
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

// 断言：相等
import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
