package com.hmdp.job;

import com.hmdp.utils.kafka.OutboxDispatcher;
import com.hmdp.utils.kafka.OutboxRetryScheduler;
import com.xxl.job.core.handler.annotation.XxlJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component("kafkaOutboxJobHandler")
@RequiredArgsConstructor
@Slf4j
public class KafkaOutboxJobHandler {

    private final OutboxDispatcher outboxDispatcher;
    private final OutboxRetryScheduler outboxRetryScheduler;

    @XxlJob("kafkaOutboxJobHandler")
    public void execute() {
        log.info("XXL-JOB trigger: kafkaOutboxJobHandler");
        outboxRetryScheduler.retryFailedMessages();
        outboxDispatcher.dispatchPendingMessages();
    }
}
