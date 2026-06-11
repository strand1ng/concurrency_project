package com.hmdp.utils.kafka;

import com.hmdp.service.IKafkaOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxRetryScheduler {

    private final IKafkaOutboxService kafkaOutboxService;

    @Scheduled(fixedDelayString = "${app.kafka.outbox.retry-interval-ms:5000}")
    public void retryFailedMessages() {
        int revived = kafkaOutboxService.reviveFailedMessages(100);
        if (revived > 0) {
            log.info("Outbox retry scheduler revived {} failed messages", revived);
        }
    }
}
