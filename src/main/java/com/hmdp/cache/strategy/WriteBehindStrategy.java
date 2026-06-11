package com.hmdp.cache.strategy;

import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Write-Behind (写回) strategy &mdash; <b>eventual consistency</b>.
 *
 * <p>Writes are applied to Redis immediately, then enqueued for asynchronous
 * batch flush to the database.  Multiple writes to the same key are merged:
 * only the latest value survives to the next flush cycle.</p>
 *
 * <p>This is a <b>plain class</b> (not a Spring Component).  The cache facade
 * instantiates it and calls {@link #flush()} from a {@code @Scheduled} method.</p>
 */
@Slf4j
public class WriteBehindStrategy {

    private final StringRedisTemplate stringRedisTemplate;
    private final ConcurrentHashMap<String, PendingWrite> writeBuffer = new ConcurrentHashMap<>();
    private volatile boolean redisAvailable = true;

    private long lastRedisDownLog;

    public WriteBehindStrategy(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    // ---------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------

    /**
     * Write-behind: set Redis immediately, then enqueue for async DB flush.
     *
     * @param keyPrefix   Redis key prefix (e.g. {@code "cache:shop:"})
     * @param id          business primary key
     * @param value       value to cache and persist
     * @param dbUpdater   callback that persists {@code value} to the database
     * @param redisTtlSec Redis TTL in seconds
     * @param <ID>        primary-key type
     */
    public <ID> void write(String keyPrefix, ID id, Object value,
                           Consumer<Object> dbUpdater, long redisTtlSec) {
        String key = keyPrefix + id;

        // 1. Write to Redis immediately
        if (redisAvailable) {
            try {
                stringRedisTemplate.opsForValue()
                        .set(key, JSONUtil.toJsonStr(value), redisTtlSec, TimeUnit.SECONDS);
                // Redis recovered after a previous failure
            } catch (Exception e) {
                handleRedisDown(e);
            }
        }

        // 2. Enqueue for async DB flush (same key overwrites → merge)
        writeBuffer.put(key, new PendingWrite(key, value, redisTtlSec, dbUpdater));
    }

    /**
     * Flush all pending writes to the database.
     * Called periodically by a {@code @Scheduled} method in the facade.
     * Entries that fail are kept in the buffer for the next cycle.
     *
     * @return number of writes successfully flushed
     */
    public int flush() {
        if (writeBuffer.isEmpty()) {
            return 0;
        }

        // Recover Redis availability with a quick probe
        if (!redisAvailable) {
            probeRedisRecovery();
        }

        int count = 0;
        Iterator<Map.Entry<String, PendingWrite>> it = writeBuffer.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PendingWrite> entry = it.next();
            PendingWrite pw = entry.getValue();
            try {
                pw.dbUpdater.accept(pw.value);
                it.remove();
                count++;
            } catch (Exception e) {
                log.error("Write-behind flush failed for key: {}, will retry on next cycle", pw.key, e);
                // Keep entry → retry next cycle.  If a new write for the same key
                // arrives before the next flush, it overwrites (merge semantics).
            }
        }
        return count;
    }

    /**
     * Return the number of pending writes awaiting flush (for monitoring).
     */
    public int pendingCount() {
        return writeBuffer.size();
    }

    // ---------------------------------------------------------------
    // Internal helpers
    // ---------------------------------------------------------------

    private void handleRedisDown(Exception e) {
        if (redisAvailable) {
            long now = System.currentTimeMillis();
            if (now - lastRedisDownLog > 30_000) {
                log.warn("Redis unavailable in write-behind: {}", e.getMessage());
                lastRedisDownLog = now;
            }
            redisAvailable = false;
        }
    }

    private void probeRedisRecovery() {
        try {
            stringRedisTemplate.opsForValue().size("_write_behind:_health");
            redisAvailable = true;
            log.info("Redis recovered in write-behind");
        } catch (Exception ignored) {
            // still down, will retry on next flush
        }
    }

    // ---------------------------------------------------------------
    // Inner class
    // ---------------------------------------------------------------

    @SuppressWarnings("unused")
    private static class PendingWrite {
        final String key;
        final Object value;
        final long redisTtlSec;
        final Consumer<Object> dbUpdater;
        volatile long lastUpdateTime = System.currentTimeMillis();

        PendingWrite(String key, Object value, long redisTtlSec,
                     Consumer<Object> dbUpdater) {
            this.key = key;
            this.value = value;
            this.redisTtlSec = redisTtlSec;
            this.dbUpdater = dbUpdater;
        }
    }
}
