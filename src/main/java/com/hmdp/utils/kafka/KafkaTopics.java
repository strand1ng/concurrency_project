package com.hmdp.utils.kafka;

public final class KafkaTopics {

    public static final String BLOG_PUSH = "blog.push";
    public static final String SECKILL_ORDERS = "seckill.orders";
    public static final String VOUCHER_STOCK_REFILL = "voucher.stock.refill.topic";
    public static final String VOUCHER_NOTIFY = "voucher.notify.topic";
    public static final String ORDER_AUTO_REFUND = "voucher.order.auto.refund.topic";
    public static final String SECKILL_RESERVATION_PREHEAT = "seckill.reservation.preheat.topic";
    public static final String RETRY_10S = "kafka.retry.10s";
    public static final String RETRY_30S = "kafka.retry.30s";
    public static final String RETRY_1M = "kafka.retry.1m";
    public static final String DLQ = "kafka.common.dlq";
    public static final String AUDIT = "kafka.audit.topic";

    private KafkaTopics() {
    }
}
