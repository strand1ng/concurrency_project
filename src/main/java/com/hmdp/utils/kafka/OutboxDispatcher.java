package com.hmdp.utils.kafka;

import com.hmdp.entity.KafkaOutboxMessage;
import com.hmdp.service.IKafkaOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.concurrent.ListenableFuture;
import org.springframework.util.concurrent.ListenableFutureCallback;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxDispatcher {

    private final IKafkaOutboxService kafkaOutboxService;
    private final ReliableProducer reliableProducer;

    @Scheduled(fixedDelayString = "${app.kafka.outbox.dispatch-interval-ms:1000}")
    public void dispatchPendingMessages() {
        List<KafkaOutboxMessage> messages = kafkaOutboxService
                .loadDispatchableMessages(resolveBatchSize());
        for (KafkaOutboxMessage message : messages) {
            if (!kafkaOutboxService.markDispatching(message.getId())) {
                continue;
            }
            dispatch(message);
        }
    }

    private void dispatch(KafkaOutboxMessage message) {
        // log.info("Outbox dispatch started, id={}, businessId={}, topic={}, messageKey={}, retryCount={}",
        //         message.getId(), message.getBusinessId(), message.getTopic(), message.getMessageKey(), message.getRetryCount());
        ListenableFuture<SendResult<String, String>> future =
                reliableProducer.sendAsync(message.getTopic(), message.getMessageKey(), message.getPayload());
        future.addCallback(new ListenableFutureCallback<SendResult<String, String>>() {
            @Override
            public void onFailure(Throwable ex) {
                int nextRetryCount = (message.getRetryCount() == null ? 0 : message.getRetryCount()) + 1;
                kafkaOutboxService.markFailed(message.getId(), nextRetryCount, ex.getMessage());
                log.error("Outbox dispatch failed, id={}, topic={}, retryCount={}, error={}",
                        message.getId(), message.getTopic(), nextRetryCount, ex.getMessage(), ex);
            }

            @Override
            public void onSuccess(SendResult<String, String> result) {
                kafkaOutboxService.markSent(message.getId());
                log.info("Outbox dispatch success, id={}, topic={}, partition={}, offset={}",
                        message.getId(), message.getTopic(),
                        result.getRecordMetadata().partition(), result.getRecordMetadata().offset());
            }
        });
    }

    private int resolveBatchSize() {
        return 50;
    }
}
