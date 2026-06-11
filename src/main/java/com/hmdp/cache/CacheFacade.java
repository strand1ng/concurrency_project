package com.hmdp.cache;

import com.hmdp.cache.hotkey.HotKeyDetector;
import com.hmdp.cache.strategy.CacheAsideStrategy;
import com.hmdp.cache.strategy.ReadThroughStrategy;
import com.hmdp.cache.strategy.WriteBehindStrategy;
import com.hmdp.cache.strategy.WriteThroughStrategy;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.annotation.PreDestroy;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 统一缓存门面。
 * 组合四大缓存策略，对外暴露统一接口。
 *
 * 一致性分类：
 *   CacheAsideStrategy  — 最终一致 (Cache-Aside + Double Delete)
 *   ReadThroughStrategy  — 最终一致 (Read-Through + Logical Expire)
 *   WriteThroughStrategy — 强一致   (Write-Through + CAS)
 *   WriteBehindStrategy  — 最终一致 (Write-Behind + batch flush)
 *
 * 跨节点同步：
 *   CanalEvictListener — Canal binlog → 自动淘汰 + 广播
 *   PubSubSyncConfig   — Redis Pub/Sub → 跨节点 L1 淘汰
 */
@Slf4j
@Service
public class CacheFacade implements CacheService {

    private final CacheAsideStrategy cacheAside;
    private final ReadThroughStrategy readThrough;
    private final WriteThroughStrategy writeThrough;
    private final WriteBehindStrategy writeBehind;
    private final CacheMetrics metrics;

    public CacheFacade(StringRedisTemplate stringRedisTemplate,
                       RedissonClient redissonClient,
                       CacheMetrics metrics) {
        this.cacheAside = new CacheAsideStrategy(stringRedisTemplate, redissonClient, metrics);
        this.readThrough = new ReadThroughStrategy(stringRedisTemplate, redissonClient, metrics);
        this.writeThrough = new WriteThroughStrategy(stringRedisTemplate, redissonClient);
        this.writeBehind = new WriteBehindStrategy(stringRedisTemplate);
        this.metrics = metrics;
        log.info("CacheFacade initialized: CacheAside + ReadThrough + WriteThrough + WriteBehind");
    }

    @Autowired(required = false)
    public void setHotKeyDetector(HotKeyDetector hotKeyDetector) {
        if (hotKeyDetector != null) {
            this.cacheAside.setHotKeyDetector(hotKeyDetector);
            log.info("HotKeyDetector wired into CacheFacade");
        }
    }

    // ================================================================
    // Cache-Aside: 经典旁路 (最终一致)
    // ================================================================

    /**
     * Cache-Aside 读。L1 → L2 → DB → 回填。
     */
    @Override
    public <ID, T> T get(String keyPrefix, ID id, Class<T> type,
                         Function<ID, T> dbFallback, CacheOptions options) {
        // Record access for hotspot detection (all strategies)
        String key = keyPrefix + id;
        cacheAside.recordHotKeyAccess(key);

        if (options.isEnableLogicalExpire()) {
            return readThrough.getWithLogicalExpire(
                    keyPrefix, id, type, dbFallback,
                    options.getLogicalExpireSeconds(), options.getRedisTtlSeconds());
        }
        return cacheAside.get(keyPrefix, id, type, dbFallback,
                options.getRedisTtlSeconds(), options.getNullValueTtlSeconds(),
                options.isEnableBreakdownGuard(), options.isEnableAvalancheGuard(),
                options.getLockWaitTimeMs());
    }

    /**
     * Cache-Aside 淘汰。删除 L2 + 淘汰 L1。
     */
    @Override
    public void evict(String key) {
        cacheAside.evict(key);
    }

    /**
     * Cache-Aside Double Delete。删缓存 → 更新DB → sleep → 再删。
     */
    public void doubleDelete(String key, Runnable dbUpdate, long delayMs) {
        cacheAside.doubleDelete(key, dbUpdate, delayMs);
    }

    // ================================================================
    // Read-Through: 读穿透 (最终一致)
    // ================================================================

    /**
     * Read-Through 批量读。
     */
    @Override
    public <ID, T> Map<ID, T> multiGet(String keyPrefix, Set<ID> ids, Class<T> type,
                                        Function<Set<ID>, Map<ID, T>> dbFallback,
                                        CacheOptions options) {
        return readThrough.multiGet(keyPrefix, ids, type, dbFallback,
                options.getRedisTtlSeconds(), options.isEnableAvalancheGuard());
    }

    /**
     * Read-Through 预热。
     */
    @Override
    public <ID> void preheat(String keyPrefix, ID id, Object value, CacheOptions options) {
        readThrough.preheat(keyPrefix, id, value, options.getLogicalExpireSeconds());
    }

    // ================================================================
    // Write-Through: 写穿透 (强一致)
    // ================================================================

    /**
     * Write-Through 写。先写缓存，再同步写DB。
     */
    @Override
    public <ID> void put(String keyPrefix, ID id, Object value, CacheOptions options) {
        throw new UnsupportedOperationException(
                "Use putWithDB(keyPrefix, id, value, dbUpdate, options) for Write-Through");
    }

    /**
     * Write-Through 写穿透。缓存 + DB 同步更新。
     */
    public <ID> void putWithDB(String keyPrefix, ID id, Object value,
                                Runnable dbUpdate, CacheOptions options) {
        writeThrough.put(keyPrefix, id, value, dbUpdate,
                options.getRedisTtlSeconds(), options.isEnableAvalancheGuard());
    }

    /**
     * Write-Through + CAS。版本号控制，旧版本不覆盖新版本。
     * version 使用 entity.getUpdateTime() 的 epoch millis。
     *
     * @return true=写入成功, false=被拒绝（旧版本）
     */
    public <ID> boolean putWithCAS(String keyPrefix, ID id, Object value, long version,
                                    Runnable dbUpdate, CacheOptions options) {
        return writeThrough.putWithCAS(keyPrefix, id, value, version, dbUpdate,
                options.getRedisTtlSeconds());
    }

    // ================================================================
    // Write-Behind: 写回 (最终一致)
    // ================================================================

    /**
     * Write-Behind 写。写 Redis → 立即返回，异步批量刷 DB。
     */
    public <ID> void writeBehind(String keyPrefix, ID id, Object value,
                                  Consumer<Object> dbUpdater, CacheOptions options) {
        writeBehind.write(keyPrefix, id, value, dbUpdater, options.getRedisTtlSeconds());
    }

    /**
     * 定时批量刷盘。由 @Scheduled 触发，默认每 5 秒。
     */
    @Scheduled(fixedDelay = 5000)
    public void flushWriteBehind() {
        try {
            int count = writeBehind.flush();
            if (count > 0) {
                log.debug("Write-Behind flushed {} writes", count);
            }
        } catch (Exception e) {
            log.error("Write-Behind flush failed", e);
        }
    }

    /**
     * Write-Behind 待刷写数量。
     */
    public int pendingWriteBehindCount() {
        return writeBehind.pendingCount();
    }

    // ================================================================
    // Pub/Sub 跨节点 L1 淘汰 (给 PubSubSyncConfig 回调用)
    // ================================================================

    /**
     * 收到其他节点广播的缓存淘汰消息，淘汰本地 L1。
     * 由 PubSubSyncConfig 的 MessageListenerAdapter 反射调用。
     */
    @SuppressWarnings("unused")
    public void onCacheEvictMessage(String key) {
        log.debug("Received cache evict broadcast: {}", key);
        cacheAside.evictLocal(key);
    }

    // ================================================================
    // 指标
    // ================================================================

    @Override
    public CacheMetrics.CacheMetricsSnapshot getMetrics() {
        return metrics.snapshot();
    }

    @PreDestroy
    public void destroy() {
        int pending = writeBehind.pendingCount();
        if (pending > 0) {
            log.info("Shutting down, flushing {} pending Write-Behind writes", pending);
            writeBehind.flush();
        }
    }
}
