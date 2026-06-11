package com.hmdp.cache.strategy;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.hash.BloomFilter;
import com.google.common.hash.Funnels;
import com.hmdp.cache.CacheMetrics;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.hmdp.cache.hotkey.HotKeyDetector;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

@Slf4j
public class CacheAsideStrategy {

    private static final Object NULL_SENTINEL = new Object();
    private static final int BLOOM_EXPECTED_INSERTIONS = 100_000;
    private static final double BLOOM_FPP = 0.01;

    private final Cache<String, Object> localCache;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;
    private final CacheMetrics metrics;
    private final BloomFilter<String> bloomFilter;

    private volatile boolean redisAvailable = true;
    private long lastRedisDownLog;
    private volatile HotKeyDetector hotKeyDetector;

    public CacheAsideStrategy(StringRedisTemplate stringRedisTemplate, RedissonClient redissonClient,
                              CacheMetrics metrics) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.redissonClient = redissonClient;
        this.metrics = metrics;

        this.localCache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(5, TimeUnit.MINUTES)
                .recordStats()
                .build();

        // Guava 布隆过滤器: 预期10万key, 1%误判率
        this.bloomFilter = BloomFilter.create(
                Funnels.stringFunnel(StandardCharsets.UTF_8),
                BLOOM_EXPECTED_INSERTIONS,
                BLOOM_FPP);

        log.info("CacheAsideStrategy initialized, L1 maxSize=10000, BloomFilter(expected={}, fpp={})",
                BLOOM_EXPECTED_INSERTIONS, BLOOM_FPP);
    }

    public void setHotKeyDetector(HotKeyDetector detector) {
        this.hotKeyDetector = detector;
    }

    /** Record access for hotspot detection. Public for CacheFacade delegation. */
    public void recordHotKeyAccess(String key) {
        if (hotKeyDetector != null) {
            hotKeyDetector.recordAccess(key);
        }
    }

    // ---- public API ----

    /**
     * Core cache-aside read.
     *
     * <p>Execution chain: L1 (Caffeine) → L2 (Redis) → BloomFilter check → DB fallback → backfill.</p>
     */
    public <ID, T> T get(String keyPrefix, ID id, Class<T> type,
                         Function<ID, T> dbFallback, long redisTtlSec, long nullTtlSec,
                         boolean enableBreakdown, boolean enableAvalanche, long lockWaitMs) {
        String key = keyPrefix + id;

        // 0. Record access for hotspot detection (Count-Min Sketch)
        if (hotKeyDetector != null) {
            hotKeyDetector.recordAccess(key);
        }

        // 1. L1 Caffeine
        Object localVal = localCache.getIfPresent(key);
        if (localVal != null) {
            if (localVal == NULL_SENTINEL) {
                metrics.recordL1NullHit();
                return null;
            }
            metrics.recordL1Hit();
            return type.cast(localVal);
        }
        metrics.recordL1Miss();

        // 2. L2 Redis
        if (redisAvailable) {
            T result = readFromRedis(key, type);
            if (result != null || isNullSentinelInRedis(key)) {
                fillL1(key, result);
                return result;
            }
        }

        // 3. BloomFilter 穿透防护: 判断 key 是否可能存在
        //    如果 BloomFilter 说"definitely not", 直接返回 null, 不查 DB
        if (bloomFilter != null && !bloomFilter.mightContain(key)) {
            metrics.recordBloomFilterReject();
            fillL1(key, null); // 缓存空值到 L1
            return null;
        }

        // 4. DB fallback with optional breakdown guard
        return queryDbWithGuard(key, id, type, dbFallback, redisTtlSec, nullTtlSec,
                enableBreakdown, enableAvalanche, lockWaitMs);
    }

    /**
     * Evict: delete L2 (Redis) + invalidate L1 (Caffeine).
     * Note: BloomFilter entries are NOT removed on evict (Bloom filter doesn't support deletion).
     */
    public void evict(String key) {
        if (redisAvailable) {
            stringRedisTemplate.delete(key);
        }
        localCache.invalidate(key);
    }

    /**
     * Evict local L1 only. Called by Pub/Sub cross-node sync.
     */
    public void evictLocal(String key) {
        localCache.invalidate(key);
    }

    /**
     * Double Delete pattern.
     */
    public void doubleDelete(String key, Runnable dbUpdate, long delayMs) {
        evict(key);
        dbUpdate.run();
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        evict(key);
    }

    // ---- internal helpers ----

    private <T> T readFromRedis(String key, Class<T> type) {
        try {
            String json = stringRedisTemplate.opsForValue().get(key);
            if (StrUtil.isNotBlank(json)) {
                metrics.recordL2Hit();
                return JSONUtil.toBean(json, type);
            }
            if (json != null && json.isEmpty()) {
                metrics.recordL2NullHit();
            } else {
                metrics.recordL2Miss();
            }
            return null;
        } catch (Exception e) {
            handleRedisDown(e);
            return null;
        }
    }

    private boolean isNullSentinelInRedis(String key) {
        try {
            String json = stringRedisTemplate.opsForValue().get(key);
            return json != null && json.isEmpty();
        } catch (Exception e) {
            handleRedisDown(e);
            return false;
        }
    }

    private <ID, T> T queryDbWithGuard(String key, ID id, Class<T> type, Function<ID, T> dbFallback,
                                       long redisTtlSec, long nullTtlSec,
                                       boolean enableBreakdown, boolean enableAvalanche,
                                       long lockWaitMs) {
        if (!enableBreakdown) {
            return queryDbAndCache(key, id, dbFallback, redisTtlSec, nullTtlSec, enableAvalanche);
        }

        RLock lock = redissonClient.getLock("lock:cache:" + key);
        AtomicInteger retryCount = new AtomicInteger(0);

        while (retryCount.get() <= 3) {
            try {
                if (lock.tryLock(lockWaitMs, -1, TimeUnit.MILLISECONDS)) {
                    try {
                        if (redisAvailable) {
                            String json = stringRedisTemplate.opsForValue().get(key);
                            if (StrUtil.isNotBlank(json)) {
                                return JSONUtil.toBean(json, type);
                            }
                            if (json != null && json.isEmpty()) {
                                return null;
                            }
                        }
                        return queryDbAndCache(key, id, dbFallback, redisTtlSec, nullTtlSec, enableAvalanche);
                    } finally {
                        if (lock.isHeldByCurrentThread()) {
                            lock.unlock();
                        }
                    }
                } else {
                    retryCount.incrementAndGet();
                    if (retryCount.get() <= 3) {
                        Thread.sleep(50);
                        if (redisAvailable) {
                            T result = readFromRedis(key, type);
                            if (result != null || isNullSentinelInRedis(key)) {
                                return result;
                            }
                        }
                    } else {
                        log.warn("Breakdown guard retries exhausted for key: {}, falling back to DB", key);
                        return queryDbAndCache(key, id, dbFallback, redisTtlSec, nullTtlSec, enableAvalanche);
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return queryDbAndCache(key, id, dbFallback, redisTtlSec, nullTtlSec, enableAvalanche);
            }
        }

        return queryDbAndCache(key, id, dbFallback, redisTtlSec, nullTtlSec, enableAvalanche);
    }

    private <ID, T> T queryDbAndCache(String key, ID id, Function<ID, T> dbFallback,
                                      long redisTtlSec, long nullTtlSec,
                                      boolean enableAvalanche) {
        T result;
        try {
            result = dbFallback.apply(id);
        } catch (Exception e) {
            throw e;
        }

        if (result == null) {
            // Penetration guard: cache null sentinel
            // Note: We do NOT add null keys to BloomFilter — they don't exist
            if (redisAvailable) {
                try {
                    stringRedisTemplate.opsForValue().set(key, "", nullTtlSec, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    handleRedisDown(ex);
                }
            }
            fillL1(key, null);
            return null;
        }

        // Key exists in DB → add to BloomFilter and cache
        bloomFilter.put(key);

        long ttl = computeRedisTtl(redisTtlSec, enableAvalanche);
        if (redisAvailable) {
            try {
                stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(result), ttl, TimeUnit.SECONDS);
            } catch (Exception ex) {
                handleRedisDown(ex);
            }
        }
        fillL1(key, result);
        return result;
    }

    private void fillL1(String key, Object value) {
        localCache.put(key, value != null ? value : NULL_SENTINEL);
    }

    private long computeRedisTtl(long baseTtlSec, boolean enableAvalanche) {
        if (!enableAvalanche || baseTtlSec <= 60) {
            return baseTtlSec;
        }
        long jitter = (long) (baseTtlSec * 0.2 * ThreadLocalRandom.current().nextDouble());
        long actual = baseTtlSec + (ThreadLocalRandom.current().nextBoolean() ? jitter : -jitter);
        return Math.max(actual, baseTtlSec / 2);
    }

    private void handleRedisDown(Exception e) {
        if (redisAvailable) {
            long now = System.currentTimeMillis();
            if (now - lastRedisDownLog > 30_000) {
                log.warn("Redis unavailable, falling back to L1+DB: {}", e.getMessage());
                lastRedisDownLog = now;
            }
            redisAvailable = false;
        }
    }
}
