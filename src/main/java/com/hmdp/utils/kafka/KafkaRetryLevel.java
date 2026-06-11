package com.hmdp.utils.kafka;

import java.time.Duration;

public enum KafkaRetryLevel {
    RETRY_10S(1, Duration.ofSeconds(10), KafkaTopics.RETRY_10S),
    RETRY_30S(2, Duration.ofSeconds(30), KafkaTopics.RETRY_30S),
    RETRY_1M(3, Duration.ofMinutes(1), KafkaTopics.RETRY_1M);

    private final int thresholdAttempt;
    private final Duration delay;
    private final String topic;

    KafkaRetryLevel(int thresholdAttempt, Duration delay, String topic) {
        this.thresholdAttempt = thresholdAttempt;
        this.delay = delay;
        this.topic = topic;
    }

    public Duration getDelay() {
        return delay;
    }

    public String getTopic() {
        return topic;
    }

    public static KafkaRetryLevel fromAttempt(int attempt) {
        if (attempt <= RETRY_10S.thresholdAttempt) {
            return RETRY_10S;
        }
        if (attempt <= RETRY_30S.thresholdAttempt) {
            return RETRY_30S;
        }
        return RETRY_1M;
    }
}
