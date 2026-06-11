package com.hmdp.utils.kafka;

import cn.hutool.core.util.IdUtil;
import com.hmdp.service.IKafkaOutboxService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OutboxEventPublisher {

    private final IKafkaOutboxService kafkaOutboxService;

    public void publish(String topic, String businessId, String messageKey, String eventType, Object payload) {
        ReliableKafkaMessage message = ReliableKafkaMessage.builder()
                .msgId(IdUtil.fastSimpleUUID())
                .businessId(businessId)
                .messageKey(messageKey)
                .eventType(eventType)
                .originalTopic(topic)
                .retryCount(0)
                .maxRetryCount(5)
                .payload(payload)
                .createdAt(System.currentTimeMillis())
                .build();
        org.slf4j.LoggerFactory.getLogger(OutboxEventPublisher.class).info(
                "Outbox publish requested, businessId={}, topic={}, messageKey={}, eventType={}",
                businessId, topic, messageKey, eventType);
        publishRaw(topic, messageKey, message);
    }

    public void publishRaw(String topic, String messageKey, ReliableKafkaMessage message) {
        org.slf4j.LoggerFactory.getLogger(OutboxEventPublisher.class).info(
                "Outbox raw publish requested, businessId={}, topic={}, messageKey={}, retryCount={}",
                message.getBusinessId(), topic, messageKey, message.getRetryCount());
        kafkaOutboxService.savePending(topic, messageKey, message);
    }
}
