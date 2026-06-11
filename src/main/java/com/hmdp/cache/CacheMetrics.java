package com.hmdp.cache;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

@Component
public class CacheMetrics {

    private static final String PREFIX = "cache";

    private final MeterRegistry registry;
    private final ConcurrentHashMap<String, Counter> counters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Timer> timers = new ConcurrentHashMap<>();
    private volatile boolean metricsEnabled = true;

    public CacheMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void setMetricsEnabled(boolean enabled) {
        this.metricsEnabled = enabled;
    }

    // ---- Counter helpers ----

    private Counter counter(String name, String... tags) {
        String cacheKey = name + "|" + String.join(",", tags);
        return counters.computeIfAbsent(cacheKey, k ->
            Counter.builder(PREFIX + "." + name)
                .tags(tags)
                .register(registry));
    }

    public void recordL1Hit()    { if (metricsEnabled) counter("hit", "tier", "l1", "result", "hit").increment(); }
    public void recordL1NullHit(){ if (metricsEnabled) counter("hit", "tier", "l1", "result", "null_hit").increment(); }
    public void recordL1Miss()   { if (metricsEnabled) counter("hit", "tier", "l1", "result", "miss").increment(); }
    public void recordL2Hit()    { if (metricsEnabled) counter("hit", "tier", "l2", "result", "hit").increment(); }
    public void recordL2NullHit(){ if (metricsEnabled) counter("hit", "tier", "l2", "result", "null_hit").increment(); }
    public void recordL2Miss()   { if (metricsEnabled) counter("hit", "tier", "l2", "result", "miss").increment(); }
    public void recordBreakdownAcquired()     { if (metricsEnabled) counter("breakdown.lock", "result", "acquired").increment(); }
    public void recordBreakdownFailed()       { if (metricsEnabled) counter("breakdown.lock", "result", "failed").increment(); }
    public void recordLogicalRebuildSuccess() { if (metricsEnabled) counter("logical.rebuild", "result", "success").increment(); }
    public void recordLogicalRebuildFailure() { if (metricsEnabled) counter("logical.rebuild", "result", "failure").increment(); }
    public void recordEviction()              { if (metricsEnabled) counter("eviction").increment(); }
    public void recordBloomFilterReject()       { if (metricsEnabled) counter("bloom.filter", "result", "reject").increment(); }

    public void recordDuration(String tier, long nanos) {
        if (!metricsEnabled) return;
        timers.computeIfAbsent("cache.get.duration." + tier, k ->
            Timer.builder(PREFIX + ".get.duration")
                .tag("tier", tier)
                .register(registry))
            .record(nanos, java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    // ---- Snapshot (reads Micrometer Counter values) ----

    public CacheMetricsSnapshot snapshot() {
        return new CacheMetricsSnapshot(
            (long) counter("hit", "tier", "l1", "result", "hit").count(),
            (long) counter("hit", "tier", "l1", "result", "null_hit").count(),
            (long) counter("hit", "tier", "l1", "result", "miss").count(),
            (long) counter("hit", "tier", "l2", "result", "hit").count(),
            (long) counter("hit", "tier", "l2", "result", "null_hit").count(),
            (long) counter("hit", "tier", "l2", "result", "miss").count(),
            (long) counter("breakdown.lock", "result", "acquired").count(),
            (long) counter("breakdown.lock", "result", "failed").count(),
            (long) counter("logical.rebuild", "result", "success").count(),
            (long) counter("logical.rebuild", "result", "failure").count(),
            (long) counter("eviction").count(),
            (long) counter("bloom.filter", "result", "reject").count()
        );
    }

    public static class CacheMetricsSnapshot {
        public final long l1Hit, l1NullHit, l1Miss;
        public final long l2Hit, l2NullHit, l2Miss;
        public final long breakdownAcquired, breakdownFailed;
        public final long logicalRebuildSuccess, logicalRebuildFailure;
        public final long evictions;
        public final long bloomFilterReject;

        CacheMetricsSnapshot(long l1Hit, long l1NullHit, long l1Miss,
                             long l2Hit, long l2NullHit, long l2Miss,
                             long breakdownAcquired, long breakdownFailed,
                             long logicalRebuildSuccess, long logicalRebuildFailure,
                             long evictions,
                             long bloomFilterReject) {
            this.l1Hit = l1Hit; this.l1NullHit = l1NullHit; this.l1Miss = l1Miss;
            this.l2Hit = l2Hit; this.l2NullHit = l2NullHit; this.l2Miss = l2Miss;
            this.breakdownAcquired = breakdownAcquired; this.breakdownFailed = breakdownFailed;
            this.logicalRebuildSuccess = logicalRebuildSuccess; this.logicalRebuildFailure = logicalRebuildFailure;
            this.evictions = evictions;
            this.bloomFilterReject = bloomFilterReject;
        }
    }
}
