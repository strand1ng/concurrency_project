-- Kafka outbox table
CREATE TABLE IF NOT EXISTS `tb_kafka_outbox` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `business_id` varchar(128) NOT NULL,
  `topic` varchar(128) NOT NULL,
  `message_key` varchar(128) NOT NULL,
  `event_type` varchar(64) NOT NULL,
  `payload` longtext NOT NULL,
  `status` tinyint(1) NOT NULL DEFAULT 0 COMMENT '0-PENDING,1-SENDING,2-SENT,3-FAILED',
  `retry_count` int(11) NOT NULL DEFAULT 0,
  `max_retry_count` int(11) NOT NULL DEFAULT 5,
  `next_retry_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `last_error` varchar(500) DEFAULT NULL,
  `version` int(11) NOT NULL DEFAULT 0,
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_outbox_status_retry` (`status`,`next_retry_time`),
  UNIQUE KEY `uk_outbox_business_topic` (`business_id`,`topic`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Strong idempotence on voucher orders
ALTER TABLE `tb_voucher_order`
  ADD UNIQUE KEY `uk_voucher_order_user_voucher` (`user_id`, `voucher_id`);
