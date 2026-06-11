package com.hmdp.cache.sync;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 热点用户 Bitmap 本地缓存（Layer 3 加速）。
 *
 * 只缓存热点用户的序列化 RoaringBitmap，不预计算任何交集。
 * 命中的时候省一次 Redis GET（取大 V 的 Bitmap）。
 *
 * Caffeine 策略：max 1000 条 + 写后 5 分钟过期 + LRU 淘汰。
 * 一致性：大 V 关注变更时，通过 Pub/Sub ({@link #onInvalidateMessage}) 跨节点失效。
 */
@Slf4j
@Component
public class HotUserBitmapCache {

    private final Cache<Long, byte[]> cache = Caffeine.newBuilder()
            .maximumSize(1000)
            .expireAfterWrite(5, TimeUnit.MINUTES)
            .recordStats()
            .removalListener((key, value, cause) ->
                    log.debug("HotUserBitmap evicted: userId={}, cause={}", key, cause))
            .build();

    /** 仅查 Caffeine，不触发加载。 */
    public byte[] getIfCached(Long userId) {
        return cache.getIfPresent(userId);
    }

    /** 写入 Caffeine。 */
    public void put(Long userId, byte[] data) {
        if (data != null) {
            cache.put(userId, data);
        }
    }

    /** 失效本地缓存。 */
    public void invalidate(Long userId) {
        cache.invalidate(userId);
        log.debug("HotUserBitmap invalidated: userId={}", userId);
    }

    /**
     * Pub/Sub 回调，格式: "123" (userId)。
     */
    public void onInvalidateMessage(String userIdStr) {
        try {
            invalidate(Long.parseLong(userIdStr));
        } catch (NumberFormatException e) {
            log.warn("Invalid bitmap invalidation message: {}", userIdStr);
        }
    }

    public Cache<Long, byte[]> getCache() {
        return cache;
    }
}
