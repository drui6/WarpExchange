package com.warpexchange.quotation;

// JUnit 测试注解
import org.junit.jupiter.api.Test;

// Mockito：模拟快照发布器并验证调用次数
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * 已处理通知消费者测试：每条通知都触发一次快照刷新，与消息内容无关。
 */
class ProcessedEventConsumerTest {

    /** 收到一条已处理通知就刷新一次快照，连续两条刷新两次。 */
    @Test
    void onProcessedShouldPublishSnapshotEveryTime() {
        SnapshotPublisher snapshotPublisher = mock(SnapshotPublisher.class);
        ProcessedEventConsumer consumer = new ProcessedEventConsumer(snapshotPublisher);

        // 收到下单已处理通知
        consumer.onProcessed("{\"sequenceId\":41,\"type\":\"CREATE_ORDER\"}");
        // 收到撤单已处理通知
        consumer.onProcessed("{\"sequenceId\":42,\"type\":\"CANCEL_ORDER\"}");

        // 断言每次通知都刷新快照
        verify(snapshotPublisher, times(2)).publish();
    }
}
