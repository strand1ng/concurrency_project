package com.hmdp.utils.kafka;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.concurrent.ListenableFuture;
import org.springframework.kafka.support.SendResult;

@Service
@RequiredArgsConstructor
@Slf4j
public class ReliableProducer {

    private final KafkaTemplate<String, String> kafkaTemplate;

    public ListenableFuture<SendResult<String, String>> sendAsync(String topic, String messageKey, String payload) {
        ListenableFuture<SendResult<String, String>> future = kafkaTemplate.send(topic, messageKey, payload);
        log.info("Kafka async send triggered, topic={}, messageKey={}", topic, messageKey);
        return future;
    }
}
