package com.hmdp.utils.kafka;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class KafkaRetryRouter {

    private final OutboxEventPublisher outboxEventPublisher;

    public void routeRetry(ReliableKafkaMessage message, Object payload) {
        int nextRetryCount = (message.getRetryCount() == null ? 0 : message.getRetryCount()) + 1;
        int maxRetryCount = message.getMaxRetryCount() == null ? 5 : message.getMaxRetryCount();
        if (nextRetryCount > maxRetryCount) {
            routeDlq(message, payload, "retry-exhausted");
            return;
        }

        KafkaRetryLevel retryLevel = KafkaRetryLevel.fromAttempt(nextRetryCount);
        ReliableKafkaMessage retryMessage = ReliableKafkaMessage.builder()
                .msgId(message.getMsgId())
                .businessId(message.getBusinessId())
                .messageKey(message.getMessageKey())
                .eventType(message.getEventType())
                .originalTopic(message.getOriginalTopic())
                .retryCount(nextRetryCount)
                .maxRetryCount(maxRetryCount)
                .nextDeliverAt(System.currentTimeMillis() + retryLevel.getDelay().toMillis())
                .payload(payload)
                .createdAt(message.getCreatedAt())
                .build();

        outboxEventPublisher.publishRaw(retryLevel.getTopic(), message.getMessageKey(), retryMessage);
    }

    public void routeDlq(ReliableKafkaMessage message, Object payload, String reason) {
        ReliableKafkaMessage dlqMessage = ReliableKafkaMessage.builder()
                .msgId(message.getMsgId())
                .businessId(message.getBusinessId())
                .messageKey(message.getMessageKey())
                .eventType(reason)
                .originalTopic(message.getOriginalTopic())
                .retryCount(message.getRetryCount())
                .maxRetryCount(message.getMaxRetryCount())
                .payload(payload)
                .createdAt(message.getCreatedAt())
                .build();
        outboxEventPublisher.publishRaw(KafkaTopics.DLQ, message.getMessageKey(), dlqMessage);
    }

    public void routeAudit(ReliableKafkaMessage message, Object payload, String reason) {
        ReliableKafkaMessage auditMessage = ReliableKafkaMessage.builder()
                .msgId(message.getMsgId())
                .businessId(message.getBusinessId())
                .messageKey(message.getMessageKey())
                .eventType(reason)
                .originalTopic(message.getOriginalTopic())
                .retryCount(message.getRetryCount())
                .maxRetryCount(message.getMaxRetryCount())
                .payload(payload)
                .createdAt(message.getCreatedAt())
                .build();
        outboxEventPublisher.publishRaw(KafkaTopics.AUDIT, message.getMessageKey(), auditMessage);
    }
}
