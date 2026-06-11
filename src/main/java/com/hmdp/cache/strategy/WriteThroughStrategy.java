package com.hmdp.cache.strategy;

import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Write-Through pattern (写穿透) — strong consistency (强一致性).
 *
 * <p>Write path: L2 Redis SET + fill L1 Caffeine + synchronous DB update.
 * All three move together; if the DB update fails, the cache is not touched.</p>
 *
 * <p>CAS variant: Uses an atomic Lua script to check a version key before
 * writing. An older version can never overwrite a newer one.</p>
 */
@Slf4j
public class WriteThroughStrategy {

    private static final Object NULL_SENTINEL = new Object();

    private final Cache<String, Object> localCache;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;
    private final DefaultRedisScript<Long> casSetScript;
    private volatile boolean redisAvailable = true;
    private long lastRedisDownLog;

    public WriteThroughStrategy(StringRedisTemplate stringRedisTemplate,
                                RedissonClient redissonClient) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.redissonClient = redissonClient;

        this.localCache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(5, TimeUnit.MINUTES)
                .build();

        this.casSetScript = new DefaultRedisScript<>(
                buildCasLuaScript(), Long.class);

        log.info("WriteThroughStrategy initialized, localCache maxSize=10000, ttl=5min");
    }

    // ---- public API ----

    /**
     * Standard write-through.
     *
     * <p>The {@code dbUpdate} Runnable is executed synchronously <b>before</b>
     * the cache is written. If it throws, the cache stays clean.</p>
     *
     * @param keyPrefix      Redis key prefix (e.g. {@code "cache:shop:"})
     * @param id             business primary key
     * @param value          value to cache (serialized to JSON)
     * @param dbUpdate       synchronous DB persistence callback
     * @param redisTtlSec    base Redis TTL in seconds
     * @param enableAvalanche whether to apply +/-20% TTL jitter
     */
    public <ID> void put(String keyPrefix, ID id, Object value,
                         Runnable dbUpdate, long redisTtlSec, boolean enableAvalanche) {
        String key = keyPrefix + id;

        // 1. DB first — fail-fast keeps cache clean
        dbUpdate.run();

        // 2. Write L2 Redis
        if (redisAvailable) {
            String json = JSONUtil.toJsonStr(value);
            long ttl = computeRedisTtl(redisTtlSec, enableAvalanche);
            try {
                stringRedisTemplate.opsForValue().set(key, json, ttl, TimeUnit.SECONDS);
            } catch (Exception e) {
                handleRedisDown(e);
            }
        }

        // 3. Fill L1 Caffeine
        fillL1(key, value);
    }

    /**
     * CAS write-through with version guard.
     *
     * <p>Only writes when {@code version >= current version in Redis}.
     * This prevents a stale in-memory object (read before the latest write)
     * from overwriting a fresher cache entry.</p>
     *
     * <p>The version key is {@code {cacheKey}:version} and stores an epoch-millis
     * value derived from the entity's {@code updateTime}.</p>
     *
     * @param keyPrefix   Redis key prefix
     * @param id          business primary key
     * @param value       value to cache
     * @param version     epoch millis from entity.getUpdateTime()
     * @param dbUpdate    synchronous DB persistence callback (runs before cache write)
     * @param redisTtlSec base Redis TTL in seconds
     * @return {@code true} if write succeeded, {@code false} if rejected (stale version)
     */
    public <ID> boolean putWithCAS(String keyPrefix, ID id, Object value, long version,
                                   Runnable dbUpdate, long redisTtlSec) {
        String key = keyPrefix + id;
        String versionKey = key + ":version";

        // 1. DB first
        dbUpdate.run();

        // 2. Atomic CAS in Redis
        if (redisAvailable) {
            String json = JSONUtil.toJsonStr(value);
            try {
                Long result = stringRedisTemplate.execute(
                        casSetScript,
                        Collections.singletonList(key),
                        key, versionKey,
                        json,
                        String.valueOf(version),
                        String.valueOf(redisTtlSec));

                if (result != null && result == 1L) {
                    fillL1(key, value);
                    return true;
                }
                return false;
            } catch (Exception e) {
                handleRedisDown(e);
                // Redis down — fall through to L1-only
            }
        }

        // Redis unavailable — write L1 unconditionally (best-effort)
        fillL1(key, value);
        return true;
    }

    // ---- internal helpers ----

    private void fillL1(String key, Object value) {
        localCache.put(key, value != null ? value : NULL_SENTINEL);
    }

    /**
     * Compute Redis TTL with optional avalanche jitter (+/- 20%).
     */
    long computeRedisTtl(long baseTtlSec, boolean enableAvalanche) {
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
            if (now - lastRedisDownLog >= 30_000) {
                log.warn("Redis unavailable in WriteThroughStrategy: {}", e.getMessage());
                lastRedisDownLog = now;
            }
            redisAvailable = false;
        }
    }

    // ---- static helpers ----

    /**
     * Inline CAS Lua script.
     *
     * <pre>
     * KEYS[1] = cache key
     * KEYS[2] = version key (cache key + ":version")
     * ARGV[1] = JSON value
     * ARGV[2] = new version (epoch millis)
     * ARGV[3] = TTL seconds
     * </pre>
     */
    private static String buildCasLuaScript() {
        return "local currentVersion = tonumber(redis.call('GET', KEYS[2]) or '0')\n"
                + "local newVersion = tonumber(ARGV[2])\n"
                + "if newVersion >= currentVersion then\n"
                + "    redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[3])\n"
                + "    redis.call('SET', KEYS[2], ARGV[2])\n"
                + "    return 1\n"
                + "end\n"
                + "return 0";
    }
}
