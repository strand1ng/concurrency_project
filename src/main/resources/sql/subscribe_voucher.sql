CREATE TABLE `tb_subscribe_voucher` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `voucher_id` bigint NOT NULL COMMENT '优惠券ID',
  `vip_level` BIGINT NOT NULL COMMENT '用户VIP等级',
  `score` BIGINT NOT NULL COMMENT '分配优先级Score',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `is_deleted` tinyint NOT NULL DEFAULT '0' COMMENT '逻辑删除 0-未删除 1-已删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_voucher` (`user_id`,`voucher_id`) COMMENT '用户+优惠券唯一索引'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='优惠券预约记录表';