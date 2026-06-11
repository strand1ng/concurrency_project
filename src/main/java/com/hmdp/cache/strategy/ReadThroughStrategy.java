package com.hmdp.cache.strategy;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.hmdp.cache.CacheMetrics;
import com.hmdp.utils.RedisData;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Read-Through 策略（最终一致性）。
 * <p>
 * 读穿透：缓存未命中时自动从 DB 加载、写入缓存、再返回。
 * 业务代码无需直接访问 DB，由策略统一管理缓存与 DB 之间的同步。
 * <p>
 * 支持逻辑过期变体：当数据逻辑过期时返回旧数据，同时异步重建缓存，
 * 避免缓存击穿导致的 DB 压力。
 */
@Slf4j
public class ReadThroughStrategy {

    private static final Object NULL_SENTINEL = new Object();

    private final Cache<String, Object> localCache;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;
    private final ThreadPoolExecutor rebuildExecutor;
    private final CacheMetrics metrics;
    private volatile boolean redisAvailable = true;
    private long lastRedisDownLog;

    public ReadThroughStrategy(StringRedisTemplate stringRedisTemplate,
                               RedissonClient redissonClient,
                               CacheMetrics metrics) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.redissonClient = redissonClient;
        this.metrics = metrics;

        this.localCache = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(5, TimeUnit.MINUTES)
                .build();

        this.rebuildExecutor = new ThreadPoolExecutor(
                4, 10, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(200),
                new ThreadPoolExecutor.CallerRunsPolicy());

        log.info("ReadThroughStrategy initialized, L1 maxSize=10000, rebuildPool core=4 max=10");
    }

    // ---- public API ----

    /**
     * 标准读穿透。L1(Caffeine) → L2(Redis) → DB → 回填 → 返回。
     *
     * @param keyPrefix      Redis key 前缀
     * @param id             业务主键
     * @param type           返回值类型
     * @param dbLoader       DB 加载函数（缓存未命中时调用）
     * @param redisTtlSec    Redis 物理 TTL（秒）
     * @param enableAvalanche 是否启用雪崩防护（TTL 随机抖动）
     * @param <ID>           主键类型
     * @param <T>            缓存值类型
     * @return 缓存值，未找到返回 null
     */
    public <ID, T> T get(String keyPrefix, ID id, Class<T> type,
                         Function<ID, T> dbLoader, long redisTtlSec,
                         boolean enableAvalanche) {
        String key = keyPrefix + id;
        long start = System.nanoTime();

        // 1. L1 Caffeine
        Object localVal = localCache.getIfPresent(key);
        if (localVal != null) {
            metrics.recordDuration("l1", System.nanoTime() - start);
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
            T result = readFromRedis(key, type, false);
            if (result != null || isNullSentinelInRedis(key)) {
                metrics.recordDuration("l2", System.nanoTime() - start);
                fillL1(key, result);
                return result;
            }
            metrics.recordL2Miss();
        }

        // 3. DB fallback
        T result = dbLoader.apply(id);
        metrics.recordDuration("db", System.nanoTime() - start);

        // 4. Backfill
        if (result == null) {
            writeNullSentinel(key);
            fillL1(key, null);
            return null;
        }

        long ttl = computeRedisTtl(redisTtlSec, enableAvalanche);
        writeToRedis(key, result, ttl);
        fillL1(key, result);
        return result;
    }

    /**
     * 逻辑过期读穿透。
     * Redis 存储 {@link RedisData} 格式 {@code {data:..., expireTime:...}}。
     * <ul>
     *   <li>未过期：直接返回数据</li>
     *   <li>已过期：返回旧数据 + 通过 Redisson 分布式锁异步重建</li>
     *   <li>未命中：从 DB 加载，以逻辑过期格式写入 Redis</li>
     * </ul>
     *
     * @param keyPrefix        Redis key 前缀
     * @param id               业务主键
     * @param type             返回值类型
     * @param dbLoader         DB 加载函数
     * @param logicalExpireSec 逻辑过期时间（秒）
     * @param redisTtlSec      Redis 物理 TTL（秒），应大于逻辑过期时间
     * @param <ID>             主键类型
     * @param <T>              缓存值类型
     * @return 缓存值，未找到返回 null
     */
    public <ID, T> T getWithLogicalExpire(String keyPrefix, ID id, Class<T> type,
                                          Function<ID, T> dbLoader,
                                          long logicalExpireSec, long redisTtlSec) {
        String key = keyPrefix + id;
        long start = System.nanoTime();

        // 1. L1 Caffeine
        Object localVal = localCache.getIfPresent(key);
        if (localVal != null) {
            metrics.recordDuration("l1", System.nanoTime() - start);
            if (localVal == NULL_SENTINEL) {
                metrics.recordL1NullHit();
                return null;
            }
            metrics.recordL1Hit();
            return type.cast(localVal);
        }
        metrics.recordL1Miss();

        // 2. L2 Redis (logical expire format)
        if (redisAvailable) {
            String json = null;
            try {
                json = stringRedisTemplate.opsForValue().get(key);
            } catch (Exception e) {
                handleRedisDown(e);
            }

            if (StrUtil.isNotBlank(json)) {
                // Not wrapped in RedisData — treat as plain value hit
                if (!json.startsWith("{\"data\":")) {
                    metrics.recordL2Hit();
                    T obj = JSONUtil.toBean(json, type);
                    fillL1(key, obj);
                    metrics.recordDuration("l2", System.nanoTime() - start);
                    return obj;
                }

                RedisData redisData = JSONUtil.toBean(json, RedisData.class);
                if (redisData.getExpireTime() != null) {
                    String innerJson = JSONUtil.toJsonStr(redisData.getData());
                    T data = JSONUtil.toBean(innerJson, type);

                    if (redisData.getExpireTime().isAfter(LocalDateTime.now())) {
                        // Not yet logically expired
                        metrics.recordL2Hit();
                        fillL1(key, data);
                        metrics.recordDuration("l2", System.nanoTime() - start);
                        return data;
                    }

                    // Logically expired — return stale data + async rebuild
                    metrics.recordL2Hit();
                    fillL1(key, data);
                    metrics.recordDuration("l2", System.nanoTime() - start);
                    rebuildExecutor.submit(
                            () -> rebuildLogical(key, id, dbLoader, logicalExpireSec));
                    return data;
                }
            }

            // Empty string = null sentinel
            if (json != null && json.isEmpty()) {
                metrics.recordL2NullHit();
                fillL1(key, null);
                metrics.recordDuration("l2", System.nanoTime() - start);
                return null;
            }
        }

        // 3. DB fallback — store in logical expire format
        T result = dbLoader.apply(id);
        metrics.recordDuration("db", System.nanoTime() - start);

        if (result == null) {
            writeNullSentinel(key);
            fillL1(key, null);
            return null;
        }

        writeLogicalToRedis(key, result, logicalExpireSec, redisTtlSec);
        fillL1(key, result);
        return result;
    }

    /**
     * 批量读穿透。
     * 执行链路：L1 过滤 → L2 MGET → DB 批量加载 → 回填 L2 + L1。
     *
     * @param keyPrefix      Redis key 前缀
     * @param ids            业务主键集合
     * @param type           返回值类型
     * @param dbLoader       DB 批量加载函数
     * @param redisTtlSec    Redis 物理 TTL（秒）
     * @param enableAvalanche 是否启用雪崩防护（TTL 随机抖动）
     * @param <ID>           主键类型
     * @param <T>            缓存值类型
     * @return id 到值的映射，未找到的 id 不出现在结果中
     */
    public <ID, T> Map<ID, T> multiGet(String keyPrefix, Set<ID> ids, Class<T> type,
                                       Function<Set<ID>, Map<ID, T>> dbLoader,
                                       long redisTtlSec, boolean enableAvalanche) {
        Map<ID, T> result = new HashMap<>();
        Set<ID> l1MissIds = new HashSet<>();

        // 1. L1 filter
        for (ID id : ids) {
            String key = keyPrefix + id;
            Object localVal = localCache.getIfPresent(key);
            if (localVal != null && localVal != NULL_SENTINEL) {
                @SuppressWarnings("unchecked")
                T val = (T) localVal;
                result.put(id, val);
            } else if (localVal == null) {
                l1MissIds.add(id);
            }
            // NULL_SENTINEL: skip — treat as known-absent
        }

        // 2. L2 Redis MGET
        if (redisAvailable && !l1MissIds.isEmpty()) {
            List<String> redisKeys = l1MissIds.stream()
                    .map(id -> keyPrefix + id)
                    .collect(Collectors.toList());
            List<String> values;
            try {
                values = stringRedisTemplate.opsForValue().multiGet(redisKeys);
            } catch (Exception e) {
                handleRedisDown(e);
                values = null;
            }

            Set<ID> stillMiss = new HashSet<>();
            int idx = 0;
            for (ID id : l1MissIds) {
                String val = values != null && idx < values.size() ? values.get(idx) : null;
                idx++;
                if (val != null) {
                    if (val.isEmpty()) {
                        fillL1(keyPrefix + id, null);
                    } else {
                        T obj = JSONUtil.toBean(val, type);
                        result.put(id, obj);
                        fillL1(keyPrefix + id, obj);
                    }
                } else {
                    stillMiss.add(id);
                }
            }
            l1MissIds = stillMiss;
        }

        // 3. DB batch fallback
        if (!l1MissIds.isEmpty()) {
            Map<ID, T> dbResult = dbLoader.apply(l1MissIds);
            if (dbResult != null) {
                long ttl = computeRedisTtl(redisTtlSec, enableAvalanche);
                for (Map.Entry<ID, T> entry : dbResult.entrySet()) {
                    ID id = entry.getKey();
                    T value = entry.getValue();
                    String key = keyPrefix + id;
                    if (value != null) {
                        result.put(id, value);
                        if (redisAvailable) {
                            try {
                                stringRedisTemplate.opsForValue()
                                        .set(key, JSONUtil.toJsonStr(value), ttl, TimeUnit.SECONDS);
                            } catch (Exception e) {
                                handleRedisDown(e);
                            }
                        }
                    } else {
                        writeNullSentinel(key);
                    }
                    fillL1(key, value);
                }
            }
            // Remaining IDs not in DB result → null sentinel
            for (ID id : l1MissIds) {
                if (!result.containsKey(id)) {
                    String key = keyPrefix + id;
                    writeNullSentinel(key);
                    fillL1(key, null);
                }
            }
        }

        return result;
    }

    /**
     * 预热：将数据以逻辑过期格式写入 Redis，同时填充 L1 本地缓存。
     *
     * @param keyPrefix        Redis key 前缀
     * @param id               业务主键
     * @param value            要预热的缓存值
     * @param logicalExpireSec 逻辑过期时间（秒）
     * @param <ID>             主键类型
     */
    public <ID> void preheat(String keyPrefix, ID id, Object value, long logicalExpireSec) {
        String key = keyPrefix + id;
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(logicalExpireSec));
        long physicalTtl = logicalExpireSec + TimeUnit.DAYS.toSeconds(1);
        if (redisAvailable) {
            try {
                stringRedisTemplate.opsForValue()
                        .set(key, JSONUtil.toJsonStr(redisData), physicalTtl, TimeUnit.SECONDS);
            } catch (Exception e) {
                handleRedisDown(e);
            }
        }
        fillL1(key, value);
        log.info("Preheat logical expire data for key: {}, logicalExpireSec: {}", key, logicalExpireSec);
    }

    // ---- internal helpers ----

    /**
     * 从 Redis 读取并反序列化。
     *
     * @param key              Redis key
     * @param type             目标类型
     * @param isLogicalExpire  是否按逻辑过期格式解析（RedisData 包装）
     * @param <T>              缓存值类型
     * @return 反序列化后的值；逻辑过期、未命中或异常时返回 null
     */
    private <T> T readFromRedis(String key, Class<T> type, boolean isLogicalExpire) {
        try {
            String json = stringRedisTemplate.opsForValue().get(key);
            if (StrUtil.isNotBlank(json)) {
                if (isLogicalExpire && json.startsWith("{\"data\":")) {
                    RedisData redisData = JSONUtil.toBean(json, RedisData.class);
                    if (redisData.getExpireTime() != null
                            && redisData.getExpireTime().isAfter(LocalDateTime.now())) {
                        metrics.recordL2Hit();
                        String innerJson = JSONUtil.toJsonStr(redisData.getData());
                        return JSONUtil.toBean(innerJson, type);
                    }
                    // logically expired — return null to trigger rebuild
                    return null;
                }
                metrics.recordL2Hit();
                return JSONUtil.toBean(json, type);
            }
            if (json != null && json.isEmpty()) {
                metrics.recordL2NullHit();
                return null;
            }
            metrics.recordL2Miss();
            return null;
        } catch (Exception e) {
            handleRedisDown(e);
            return null;
        }
    }

    /**
     * 检查 Redis 中是否存在空值哨兵（穿透防护标记）。
     */
    private boolean isNullSentinelInRedis(String key) {
        try {
            String json = stringRedisTemplate.opsForValue().get(key);
            return json != null && json.isEmpty();
        } catch (Exception e) {
            handleRedisDown(e);
            return false;
        }
    }

    /**
     * 异步重建逻辑过期的缓存数据。
     * 使用 Redisson 分布式锁保证只有一个线程执行 DB 查询，
     * 获取锁后 double check 避免重复重建。
     *
     * @param key              Redis key
     * @param id               业务主键
     * @param dbLoader         DB 加载函数
     * @param logicalExpireSec 逻辑过期时间（秒）
     * @param <ID>             主键类型
     * @param <T>              缓存值类型
     */
    private <ID, T> void rebuildLogical(String key, ID id,
                                        Function<ID, T> dbLoader,
                                        long logicalExpireSec) {
        long threadId = Thread.currentThread().getId();
        RLock lock = redissonClient.getLock("lock:cache:" + key);
        try {
            if (lock.tryLock(0, -1, TimeUnit.SECONDS)) {
                try {
                    // Double check: another thread may have already rebuilt
                    String checkJson = stringRedisTemplate.opsForValue().get(key);
                    if (StrUtil.isNotBlank(checkJson)) {
                        RedisData checkData = JSONUtil.toBean(checkJson, RedisData.class);
                        if (checkData.getExpireTime() != null
                                && checkData.getExpireTime().isAfter(LocalDateTime.now())) {
                            return;
                        }
                    }

                    T newValue = dbLoader.apply(id);
                    if (newValue != null) {
                        RedisData redisData = new RedisData();
                        redisData.setData(newValue);
                        redisData.setExpireTime(
                                LocalDateTime.now().plusSeconds(logicalExpireSec));
                        long physicalTtl = logicalExpireSec + TimeUnit.DAYS.toSeconds(1);
                        stringRedisTemplate.opsForValue()
                                .set(key, JSONUtil.toJsonStr(redisData),
                                        physicalTtl, TimeUnit.SECONDS);
                        fillL1(key, newValue);
                    }
                    metrics.recordLogicalRebuildSuccess();
                } finally {
                    lock.unlockAsync(threadId);
                }
            }
        } catch (Exception e) {
            metrics.recordLogicalRebuildFailure();
            log.warn("Logical expire rebuild failed for key: {}", key, e);
        }
    }

    /**
     * 填充 L1 本地缓存（Caffeine）。
     */
    private void fillL1(String key, Object value) {
        localCache.put(key, value != null ? value : NULL_SENTINEL);
    }

    /**
     * 计算 Redis TTL，启用雪崩防护时加入 ±20% 随机抖动。
     *
     * @param baseTtlSec      基础 TTL（秒）
     * @param enableAvalanche 是否启用雪崩防护
     * @return 实际使用的 TTL（秒）
     */
    private long computeRedisTtl(long baseTtlSec, boolean enableAvalanche) {
        if (!enableAvalanche || baseTtlSec <= 60) {
            return baseTtlSec;
        }
        long jitter = (long) (baseTtlSec * 0.2 * ThreadLocalRandom.current().nextDouble());
        long actual = baseTtlSec + (ThreadLocalRandom.current().nextBoolean() ? jitter : -jitter);
        return Math.max(actual, baseTtlSec / 2);
    }

    /**
     * 将值以普通 JSON 格式写入 Redis。
     */
    private void writeToRedis(String key, Object value, long ttlSec) {
        if (redisAvailable) {
            try {
                stringRedisTemplate.opsForValue()
                        .set(key, JSONUtil.toJsonStr(value), ttlSec, TimeUnit.SECONDS);
            } catch (Exception e) {
                handleRedisDown(e);
            }
        }
    }

    /**
     * 将值以逻辑过期格式（RedisData 包装）写入 Redis。
     */
    private void writeLogicalToRedis(String key, Object value,
                                     long logicalExpireSec, long redisTtlSec) {
        if (redisAvailable) {
            try {
                RedisData redisData = new RedisData();
                redisData.setData(value);
                redisData.setExpireTime(LocalDateTime.now().plusSeconds(logicalExpireSec));
                stringRedisTemplate.opsForValue()
                        .set(key, JSONUtil.toJsonStr(redisData), redisTtlSec, TimeUnit.SECONDS);
            } catch (Exception e) {
                handleRedisDown(e);
            }
        }
    }

    /**
     * 写入空值哨兵（穿透防护），TTL 固定 2 分钟。
     */
    private void writeNullSentinel(String key) {
        if (redisAvailable) {
            try {
                stringRedisTemplate.opsForValue()
                        .set(key, "", 2, TimeUnit.MINUTES);
            } catch (Exception e) {
                handleRedisDown(e);
            }
        }
    }

    /**
     * Redis 不可用时的降级处理。限流告警（30s 一次），标记 redisAvailable = false。
     */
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
