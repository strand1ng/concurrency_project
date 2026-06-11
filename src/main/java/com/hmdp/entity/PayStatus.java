package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.EnumValue;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 支付子状态。
 * 业务意义: 描述支付流程的精细化阶段。
 */
public enum PayStatus {
    UNPAID(1, "未支付"),
    PAYING(2, "支付处理中"),
    PAID(3, "已支付"),
    REFUNDING(4, "退款中"),
    FULLY_REFUNDED(5, "已全额退款"),
    PARTIAL_REFUNDED(6, "已部分退款");

    @EnumValue
    private final int code;
    @JsonValue
    private final String label;

    PayStatus(int code, String label) {
        this.code = code;
        this.label = label;
    }

    public int getCode() { return code; }
    public String getLabel() { return label; }
}
