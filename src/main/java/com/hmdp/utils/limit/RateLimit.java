package com.hmdp.utils.limit;

import java.lang.annotation.*;

/**
 * 分布式限流自定义注解。
 * 可以将其挂载于任何 Controller / Service 方法上，利用 AOP 自动拦截。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RateLimit {

    /**
     * 选用的限流策略：SLIDING_WINDOW(防刷), TOKEN_BUCKET(平滑), BOTH(组合双防)
     */
    LimitPolicy policy() default LimitPolicy.BOTH;

    // ================= 滑动窗口参数设定 =================
    /**
     * 滑动窗口的统计时间跨度 (毫秒)
     */
    long windowMs() default 5000L;
    
    /**
     * 该窗口内允许的最大请求次数 (超过即被视为恶意黑客/爬虫)
     */
    long windowMaxRequests() default 30L;
    
    /**
     * 触发报警后拉入小黑屋封锁的时长 (毫秒)
     */
    long banDurationMs() default 3600000L; 

    // ================= 令牌桶参数设定 =================
    /**
     * 瞬发容量上限 (能最高并发承载几个请求)
     */
    long bucketCapacity() default 5L;
    
    /**
     * 每秒配额生成速率 (恢复速度)
     */
    long bucketFillRate() default 2L;
}
