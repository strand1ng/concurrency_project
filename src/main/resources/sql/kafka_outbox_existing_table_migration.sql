-- Migration for an existing tb_kafka_outbox table created before version/CAS was introduced.
-- Run this only when tb_kafka_outbox already exists and does not contain the version column yet.

ALTER TABLE `tb_kafka_outbox`
  ADD COLUMN IF NOT EXISTS `version` int(11) NOT NULL DEFAULT 0 AFTER `last_error`;

ALTER TABLE `tb_voucher_order`
  ADD UNIQUE KEY `uk_voucher_order_user_voucher` (`user_id`, `voucher_id`);
