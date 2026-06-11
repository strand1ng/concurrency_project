package com.hmdp.utils.kafka;

import cn.hutool.json.JSONUtil;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class DelayQueueProcessor {

    private final OutboxEventPublisher outboxEventPublisher;
    private final FeishuAlertNotifier feishuAlertNotifier;

    @KafkaListener(topics = {
            KafkaTopics.RETRY_10S,
            KafkaTopics.RETRY_30S,
            KafkaTopics.RETRY_1M
    }, groupId = "kafka-retry-group", containerFactory = "kafkaListenerContainerFactory")
    public void listenDelayQueue(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        if (message.getNextDeliverAt() == null || message.getOriginalTopic() == null) {
            log.error("Retry message missing metadata, payload={}", record.value());
            KafkaConsumerCommitHelper.commit(consumer, record);
            return;
        }
        try {
            long waitMillis = message.getNextDeliverAt() - System.currentTimeMillis();
            if (waitMillis > 0) {
                Thread.sleep(waitMillis);
            }
            outboxEventPublisher.publishRaw(message.getOriginalTopic(), message.getMessageKey(), message);
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            feishuAlertNotifier.notifyDlq("Kafka Retry Interrupted", "payload=" + record.value());
            throw new IllegalStateException("Retry topic forwarding interrupted", e);
        }
    }
}
