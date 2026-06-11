package com.hmdp.config;

import com.hmdp.utils.kafka.KafkaTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    @Value("${app.kafka.topic.partitions.main:6}")
    private int mainPartitions;

    @Value("${app.kafka.topic.partitions.default:3}")
    private int defaultPartitions;

    @Value("${app.kafka.topic.replication-factor:1}")
    private short replicationFactor;

    @Value("${app.kafka.topic.min-insync-replicas:1}")
    private String minInsyncReplicas;

    @Bean
    public NewTopic seckillOrdersTopic() {
        return buildTopic(KafkaTopics.SECKILL_ORDERS, mainPartitions);
    }

    @Bean
    public NewTopic voucherStockRefillTopic() {
        return buildTopic(KafkaTopics.VOUCHER_STOCK_REFILL, defaultPartitions);
    }

    @Bean
    public NewTopic voucherNotifyTopic() {
        return buildTopic(KafkaTopics.VOUCHER_NOTIFY, defaultPartitions);
    }

    @Bean
    public NewTopic orderAutoRefundTopic() {
        return buildTopic(KafkaTopics.ORDER_AUTO_REFUND, defaultPartitions);
    }

    @Bean
    public NewTopic retry10sTopic() {
        return buildTopic(KafkaTopics.RETRY_10S, defaultPartitions);
    }

    @Bean
    public NewTopic retry30sTopic() {
        return buildTopic(KafkaTopics.RETRY_30S, defaultPartitions);
    }

    @Bean
    public NewTopic retry1mTopic() {
        return buildTopic(KafkaTopics.RETRY_1M, defaultPartitions);
    }

    @Bean
    public NewTopic dlqTopic() {
        return buildTopic(KafkaTopics.DLQ, defaultPartitions);
    }

    @Bean
    public NewTopic auditTopic() {
        return buildTopic(KafkaTopics.AUDIT, defaultPartitions);
    }

    private NewTopic buildTopic(String topicName, int partitions) {
        return TopicBuilder.name(topicName)
                .partitions(partitions)
                .replicas(replicationFactor)
                .config("min.insync.replicas", minInsyncReplicas)
                .build();
    }
}
