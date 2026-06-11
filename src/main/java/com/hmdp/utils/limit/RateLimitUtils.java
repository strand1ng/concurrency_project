package com.hmdp.utils.limit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.util.Arrays;

/**
 * 极致双防线：滑动窗口 + 令牌桶 前置授权限流器
 * 第一道防线 (滑动窗口)：识别爬虫暴力暴刷，实现"拉入黑名单"动态封禁。
 * 第二道防线 (令牌桶)：业务层平滑整流，实现超载流量的拒绝。
 */
@Slf4j
@Component
public class RateLimitUtils {

    private final StringRedisTemplate stringRedisTemplate;
    
    private DefaultRedisScript<Long> slidingWindowScript;
    private DefaultRedisScript<Long> tokenBucketScript;

    // 滑动窗口规则常量 (防止暴刷)
    private static final long DDOS_WINDOW_MS = 5000L;          // 5秒窗口
    private static final long DDOS_MAX_REQUESTS = 30L;         // 5秒内若超过30次请求，判定为刷子
    private static final long DDOS_BAN_DURATION_MS = 3600000L; // 黑名单直接封禁 1 小时！

    // 令牌桶规则常量 (平滑流量)
    private static final long BUCKET_CAPACITY = 5L;            // 爆发容量最多 5 次并发
    private static final long BUCKET_FILL_RATE = 2L;           // 稳定生成速度：每秒恢复 2 个请求配额

    public RateLimitUtils(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @PostConstruct
    public void init() {
        // 加载滑动窗口 Lua
        slidingWindowScript = new DefaultRedisScript<>();
        slidingWindowScript.setLocation(new ClassPathResource("lua/sliding_window_defense.lua"));
        slidingWindowScript.setResultType(Long.class);

        // 加载令牌桶 Lua
        tokenBucketScript = new DefaultRedisScript<>();
        tokenBucketScript.setLocation(new ClassPathResource("lua/token_bucket_limiter.lua"));
        tokenBucketScript.setResultType(Long.class);
    }

    /**
     * 【泛型适配】滑动窗口安检层
     * @return true=安全放行 false=已被拉黑或触发拉黑
     */
    public boolean checkSlidingWindow(String clientIp, long windowMs, long maxRequests, long banDurationMs) {
        String blacklistPrefix = "blacklist:ip:";
        String windowKey = "ddos:window:" + clientIp;
        Long slidingResult = stringRedisTemplate.execute(
                slidingWindowScript,
                Arrays.asList(blacklistPrefix, windowKey),
                clientIp,
                String.valueOf(windowMs),
                String.valueOf(maxRequests),
                String.valueOf(System.currentTimeMillis()),
                String.valueOf(banDurationMs)
        );

        if (slidingResult == null) return false;
        if (slidingResult == -1L) {
            log.warn("⛔ 命中前置黑名单！拦截恶意请求: {}", clientIp);
            return false;
        }
        if (slidingResult == -2L) {
            log.error("💥 检测到异常暴刷，已将该 IP 拉入黑名单封禁时长 {} ms: {}", banDurationMs, clientIp);
            return false;
        }
        return true;
    }

    /**
     * 【泛型适配】令牌桶业务限流层
     * @return true=获取令牌成功 false=令牌耗尽被限流
     */
    public boolean checkTokenBucket(String clientIp, long capacity, long fillRate) {
        String bucketTkKey = "rate:token:" + clientIp;
        String bucketTsKey = "rate:timestamp:" + clientIp;
        Long tokenResult = stringRedisTemplate.execute(
                tokenBucketScript,
                Arrays.asList(bucketTkKey, bucketTsKey),
                String.valueOf(capacity),
                String.valueOf(fillRate),
                "1", 
                String.valueOf(System.currentTimeMillis())
        );
        if (tokenResult != null && tokenResult == 1L) {
            log.debug("✅ 前置令牌授权通过: {}", clientIp);
            return true;
        } else {
            log.warn("⚠️ 业务流量超载，触发令牌桶降级拒载: {}", clientIp);
            return false;
        }
    }

    /**
     * 兼容遗留的硬编码前置授权入口 (给 DoubleAlgorithmLimitTest.java 继续使用)
     */
    public boolean authorizeRequest(String clientIp) {
        // 第一道防线 (滑动窗口)
        boolean sv = checkSlidingWindow(clientIp, DDOS_WINDOW_MS, DDOS_MAX_REQUESTS, DDOS_BAN_DURATION_MS);
        if (!sv) return false;
        
        // 第二道防线 (令牌桶)
        return checkTokenBucket(clientIp, BUCKET_CAPACITY, BUCKET_FILL_RATE);
    }
}
