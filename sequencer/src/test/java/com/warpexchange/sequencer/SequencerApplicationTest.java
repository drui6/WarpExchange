package com.warpexchange.sequencer;

// JUnit 测试注解
import org.junit.jupiter.api.Test;
// Spring 测试与依赖注入、配置读取
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

// 断言：相等 / 非空 / 同一实例
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * 定序进程骨架测试：验证应用上下文能启动，定序器、事件存储、生产者与接口以单例注册，
 * 且定序器从库中最大序号续号。
 */
@SpringBootTest(classes = SequencerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class SequencerApplicationTest {

    /** Spring 应用上下文，用来取 Bean。 */
    @Autowired
    private ApplicationContext context;

    /** 配置项 spring.application.name。 */
    @Value("${spring.application.name}")
    private String applicationName;

    /** 配置项 server.port。 */
    @Value("${server.port}")
    private int serverPort;

    /** 定序器、事件存储、生产者与控制器应作为单例 Bean 存在。 */
    @Test
    void contextShouldExposeSequencerBeansAsSingletons() {
        Sequencer sequencer = context.getBean(Sequencer.class);
        // 从容器取出事件存储
        EventStore eventStore = context.getBean(EventStore.class);
        // 从容器取出事件生产者
        EventProducer eventProducer = context.getBean(EventProducer.class);
        // 从容器取出定序控制器
        SequencerController controller = context.getBean(SequencerController.class);

        // 四个 Bean 都非空
        assertNotNull(sequencer);
        assertNotNull(eventStore);
        assertNotNull(eventProducer);
        assertNotNull(controller);
        assertSame(sequencer, context.getBean(Sequencer.class));
        assertSame(eventStore, context.getBean(EventStore.class));
        assertSame(eventProducer, context.getBean(EventProducer.class));
        assertSame(controller, context.getBean(SequencerController.class));
        // 空表启动：定序器从 0 开始续号
        assertEquals(eventStore.maxSequenceId(), sequencer.getLastSequenceId());
    }

    /** application.yml 中的应用名和端口配置正确。 */
    @Test
    void applicationYmlShouldConfigureNameAndPort() {
        assertEquals("warp-sequencer", applicationName);
        // 端口固定为 8085
        assertEquals(8085, serverPort);
    }
}
