package com.hmdp.utils.limit;

public enum LimitPolicy {
    /**
     * 仅使用滑动窗口（常用于防刷、防恶意攻击、封禁黑名单）
     */
    SLIDING_WINDOW,

    /**
     * 仅使用令牌桶（常用于保护孱弱下游，平滑削峰）
     */
    TOKEN_BUCKET,

    /**
     * 双剑合璧：滑动窗口防刷底线 + 令牌桶业务平滑限流
     */
    BOTH
}
