package com.hmdp.interfaces.context;

import java.lang.annotation.*;

/**
 * 上下文作用域项提及注解。
 * 用于标记需要在特定上下文作用域内处理的业务方法，
 * 将相关数据项（如userIdList）封装到ReliableKafkaMessage中进行传递。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ContextScopeItemMention {
    
    /**
     * 指定上下文作用域的业务标识符
     * 例如: "voucher-reservation"
     */
    String scope() default "";
    
    /**
     * 指定要封装的数据项名称
     * 例如: "userIdList"
     */
    String item() default "";
    
    /**
     * 指定消息主题
     * 例如: "seckill-reservation-preheat"
     */
    String topic() default "";
    
    /**
     * 指定事件类型
     * 例如: "VOUCHER_RESERVATION_PREHEAT"
     */
    String eventType() default "";
    
    /**
     * 指定Redis key前缀模板
     * 例如: "seckill:eligible:{voucherId}"
     */
    String redisKeyTemplate() default "";
}