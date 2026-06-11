package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 订单主状态。
 * 业务意义: 描述订单本身的生命周期阶段。
 */
public enum OrderStatus {
    PENDING(1, "待处理"),
    PAID(2, "已支付"),
    CANCELED(3, "已取消"),
    COMPLETED(4, "已完成");

    @EnumValue
    private final int code;
    @JsonValue
    private final String label;

    OrderStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int getCode() { return code; }
    public String getLabel() { return label; }
}
