package com.warpexchange.sequencer;

// Spring Boot 启动与自动配置、Bean 声明
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/**
 * 定序系统独立进程入口：全局发号、事件落库、投递 Kafka。
 * 同一时刻只能运行一个实例，否则序号会重复、链条会断。
 */
@SpringBootApplication
public class SequencerApplication {

    /**
     * 应用启动入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(SequencerApplication.class, args);
    }

    /**
     * 定序器从库中最大序号续号，重启不重号。
     *
     * @param eventStore 事件存储，用于查询已落库的最大序号
     * @return 定序器单例
     */
    @Bean
    public Sequencer sequencer(EventStore eventStore) {
        return new Sequencer(eventStore.maxSequenceId());
    }
}
