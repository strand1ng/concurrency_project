package com.hmdp.interfaces;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface KafkaIdempotent {
    /**
     * SpEL表达式，用于从参数中提取业务唯一Key
     * 例如: "#message.payload.businessId"
     */
    String key();
    
    /**
     * 幂等Key过期时间 (秒)，防止死锁
     */
    long ttl() default 3600;
}