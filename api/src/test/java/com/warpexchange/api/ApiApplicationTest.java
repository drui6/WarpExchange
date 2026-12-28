package com.warpexchange.api;

import com.warpexchange.engine.TradingEngine;
import com.warpexchange.sequencer.Sequencer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * API 骨架测试：验证应用上下文能启动，定序器和引擎以单例 Bean 注册，配置项正确。
 */
@SpringBootTest(classes = ApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ApiApplicationTest {

    @Autowired
    private ApplicationContext context;

    @Value("${spring.application.name}")
    private String applicationName;

    @Value("${server.port}")
    private int serverPort;

    @Test
    void contextShouldExposeSequencerAndEngineAsSingletons() {
        Sequencer sequencer = context.getBean(Sequencer.class);
        TradingEngine engine = context.getBean(TradingEngine.class);

        assertNotNull(sequencer);
        assertNotNull(engine);
        assertSame(sequencer, context.getBean(Sequencer.class));
        assertSame(engine, context.getBean(TradingEngine.class));
    }

    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-api", applicationName);
        assertEquals(8081, serverPort);
    }
}
