package com.warpexchange.quotation;

// Spring Kafka 监听注解与组件注解
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 已处理通知消费者：引擎状态更新后刷新行情快照。
 * 挂单、撤单不产生交，靠这条通知让盘口及时更新。
 */
@Component
public class ProcessedEventConsumer {

    /** 快照发布器：重新查询引擎盘口并写入 Redis、通知推送系统。 */
    private final SnapshotPublisher snapshotPublisher;

    /**
     * 创建已处理通知消费者。
     *
     * @param snapshotPublisher 快照发布器
     */
    public ProcessedEventConsumer(SnapshotPublisher snapshotPublisher) {
        this.snapshotPublisher = snapshotPublisher;
    }

    /**
     * 消费一条已处理通知：引擎状态已更新，直接刷新行情快照。
     *
     * @param json 已处理通知 JSON 消息体
     */
    @KafkaListener(topics = "processed-events", groupId = "quotation-processed")
    public void onProcessed(String json) {
        snapshotPublisher.publish();
    }
}
