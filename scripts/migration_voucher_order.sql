-- Experiment 4: Refactor tb_voucher_order
-- Split 'status' into 'order_status' + 'pay_status', add 'version' for optimistic locking

ALTER TABLE tb_voucher_order
    ADD COLUMN order_status  TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '订单状态: 1=正常, 4=已取消' AFTER pay_type,
    ADD COLUMN pay_status    TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '支付状态: 1=待支付, 2=已支付, 3=已核销, 5=退款中, 6=已退款' AFTER order_status,
    ADD COLUMN version       INT              NOT NULL DEFAULT 0  COMMENT '乐观锁版本号' AFTER pay_status;

-- Migrate existing data: map old status values to new columns
UPDATE tb_voucher_order SET
    order_status = CASE
        WHEN status = 4 THEN 4   -- 已取消
        ELSE 1                    -- 其他情况订单正常
    END,
    pay_status = CASE
        WHEN status = 2 THEN 2   -- 已支付
        WHEN status = 3 THEN 3   -- 已核销
        WHEN status = 5 THEN 5   -- 退款中
        WHEN status = 6 THEN 6   -- 已退款
        ELSE 1                    -- 待支付
    END
WHERE status IS NOT NULL;

-- Drop old status column
ALTER TABLE tb_voucher_order DROP COLUMN status;
