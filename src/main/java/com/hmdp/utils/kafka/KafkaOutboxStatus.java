package com.hmdp.utils.kafka;

public final class KafkaOutboxStatus {

    public static final int PENDING = 0;
    public static final int SENDING = 1;
    public static final int SENT = 2;
    public static final int FAILED = 3;

    private KafkaOutboxStatus() {
    }
}
