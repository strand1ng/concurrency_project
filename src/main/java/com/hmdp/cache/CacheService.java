package com.hmdp.cache;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 企业级统一多级缓存服务。
 * 内置：穿透防护(空值缓存) + 击穿防护(Redisson互斥锁) +
 *       雪崩防护(随机化TTL) + 热点逻辑过期 + L1/L2自动同步。
 */
public interface CacheService {

    /**
     * 缓存读取（核心方法）。
     * 执行链路：L1(Caffeine) → L2(Redis) → DB fallback
     * 根据 CacheOptions 自动启用各项防护。
     *
     * @param <ID>      业务主键类型（如 Long, String）
     * @param <T>       缓存值类型
     */
    <ID, T> T get(String keyPrefix, ID id, Class<T> type,
                  Function<ID, T> dbFallback, CacheOptions options);

    /**
     * 批量读取。
     * 先批量查 L1 → 剩余 miss 的批量查 L2(Redis MGET) →
     * 剩余 miss 的批量查 DB → 回填 L2 + L1。
     */
    <ID, T> Map<ID, T> multiGet(String keyPrefix, Set<ID> ids, Class<T> type,
                                Function<Set<ID>, Map<ID, T>> dbFallback,
                                CacheOptions options);

    /**
     * 写入/更新缓存。更新 L2(Redis SET) + 淘汰 L1。
     * 发送 Pub/Sub 通知其他节点淘汰 L1。
     */
    <ID> void put(String keyPrefix, ID id, Object value, CacheOptions options);

    /**
     * 淘汰缓存。删除 L2 + 淘汰 L1 + Pub/Sub 广播。
     */
    void evict(String key);

    /**
     * 预热热点数据。直接写入逻辑过期格式到 Redis，
     * 并填充 L1 Caffeine。
     */
    <ID> void preheat(String keyPrefix, ID id, Object value, CacheOptions options);

    /**
     * 获取当前缓存指标快照（Micrometer MeterRegistry 之外的手动查询入口）。
     */
    CacheMetrics.CacheMetricsSnapshot getMetrics();
}
