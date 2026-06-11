package com.hmdp.utils.kafka;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;

import java.util.Collections;
import java.util.Map;

@Slf4j
public final class KafkaConsumerCommitHelper {

    private KafkaConsumerCommitHelper() {
    }

    public static void commit(Consumer<?, ?> consumer, ConsumerRecord<?, ?> record) {
        TopicPartition topicPartition = new TopicPartition(record.topic(), record.partition());
        Map<TopicPartition, OffsetAndMetadata> offsets = Collections.singletonMap(
                topicPartition, new OffsetAndMetadata(record.offset() + 1));
        consumer.commitSync(offsets);
        consumer.commitAsync(offsets, null);
        log.info("Kafka offset committed, topic={}, partition={}, nextOffset={}",
                record.topic(), record.partition(), record.offset() + 1);
    }
}
