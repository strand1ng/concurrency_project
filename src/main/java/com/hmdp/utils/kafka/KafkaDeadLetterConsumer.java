package com.hmdp.utils.kafka;

import cn.hutool.json.JSONUtil;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class KafkaDeadLetterConsumer {

    private final Counter dlqCounter;
    private final FeishuAlertNotifier feishuAlertNotifier;

    public KafkaDeadLetterConsumer(MeterRegistry meterRegistry, FeishuAlertNotifier feishuAlertNotifier) {
        this.dlqCounter = Counter.builder("app.kafka.dlq.messages.total")
                .description("Total number of Kafka messages moved to DLQ")
                .register(meterRegistry);
        this.feishuAlertNotifier = feishuAlertNotifier;
    }

    @KafkaListener(topics = KafkaTopics.DLQ, groupId = "kafka-dlq-group",
            containerFactory = "kafkaListenerContainerFactory")
    public void onDeadLetter(ConsumerRecord<String, String> record, org.apache.kafka.clients.consumer.Consumer<String, String> consumer) {
        dlqCounter.increment();
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        log.error("Kafka message moved to custom DLQ, topic={}, partition={}, offset={}, businessId={}, originalTopic={}, retryCount={}, payload={}",
                record.topic(), record.partition(), record.offset(), message.getBusinessId(),
                message.getOriginalTopic(), message.getRetryCount(), record.value());
        feishuAlertNotifier.notifyDlq(
                "Kafka DLQ Alert",
                "businessId=" + message.getBusinessId() + ", originalTopic=" + message.getOriginalTopic()
                        + ", retryCount=" + message.getRetryCount());
        KafkaConsumerCommitHelper.commit(consumer, record);
    }
}
