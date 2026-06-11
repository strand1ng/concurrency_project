package com.hmdp.cache.hotkey;

import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Sliding-window hotspot detector using Count-Min Sketch.
 *
 * Architecture: window is divided into N time buckets.
 * Every bucketInterval, the oldest bucket is rotated out (reset).
 * Detection: when estimated frequency across all valid buckets ≥ threshold, key is "hot".
 */
@Slf4j
public class HotKeyDetector {

    private final int bucketCount;
    private final long bucketIntervalMs;
    private final long hotThreshold;
    private final int cmsWidth;
    private final int cmsDepth;
    private final Consumer<String> onHotKey;
    private final Consumer<String> onCoolDown;

    private final CountMinSketch[] buckets;
    private volatile int currentBucket;
    private final ScheduledExecutorService scheduler;
    private volatile boolean running;

    private HotKeyDetector(Builder builder) {
        this.bucketCount = builder.bucketCount;
        this.bucketIntervalMs = builder.bucketIntervalMs;
        this.hotThreshold = builder.hotThreshold;
        this.cmsWidth = builder.cmsWidth;
        this.cmsDepth = builder.cmsDepth;
        this.onHotKey = builder.onHotKey;
        this.onCoolDown = builder.onCoolDown;

        this.buckets = new CountMinSketch[bucketCount];
        for (int i = 0; i < bucketCount; i++) {
            buckets[i] = new CountMinSketch(cmsWidth, cmsDepth);
        }
        this.currentBucket = 0;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "hotkey-detector");
            t.setDaemon(true);
            return t;
        });
    }

    public static Builder builder() { return new Builder(); }

    public void start() {
        running = true;
        scheduler.scheduleAtFixedRate(this::rotateBucket, bucketIntervalMs, bucketIntervalMs, TimeUnit.MILLISECONDS);
        log.info("HotKeyDetector started: window={}s, buckets={}, threshold={}",
                bucketCount * bucketIntervalMs / 1000, bucketCount, hotThreshold);
    }

    public void stop() {
        running = false;
        scheduler.shutdownNow();
    }

    /** Record a cache access. Called on every read — must be fast. */
    public void recordAccess(String key) {
        if (!running) return;
        buckets[currentBucket].add(key);
    }

    public boolean isHot(String key) {
        return estimateFrequency(key) >= hotThreshold;
    }

    public long estimateFrequency(String key) {
        long total = 0;
        for (CountMinSketch bucket : buckets) {
            total += bucket.estimate(key);
        }
        return total;
    }

    public long getHotThreshold() { return hotThreshold; }

    /** Periodically check a key and fire callbacks. */
    public void checkAndNotify(String key) {
        if (isHot(key)) {
            try { onHotKey.accept(key); } catch (Exception e) {
                log.warn("HotKey onHotKey failed: {}", e.getMessage());
            }
        } else if (estimateFrequency(key) < hotThreshold / 2) {
            try { onCoolDown.accept(key); } catch (Exception ignored) {}
        }
    }

    private void rotateBucket() {
        int nextBucket = (currentBucket + 1) % bucketCount;
        buckets[nextBucket].reset();
        currentBucket = nextBucket;
    }

    // ---------------------------------------------------------------
    // Builder
    // ---------------------------------------------------------------
    public static class Builder {
        private int windowSize = 10;
        private TimeUnit windowUnit = TimeUnit.SECONDS;
        private int bucketCount = 10;
        private long hotThreshold = 50;
        private int cmsWidth = 2000;
        private int cmsDepth = 4;
        private Consumer<String> onHotKey = k -> {};
        private Consumer<String> onCoolDown = k -> {};
        private long bucketIntervalMs;

        public Builder windowSize(int size, TimeUnit unit) { this.windowSize = size; this.windowUnit = unit; return this; }
        public Builder bucketCount(int count) { this.bucketCount = count; return this; }
        public Builder hotThreshold(long threshold) { this.hotThreshold = threshold; return this; }
        public Builder cmsWidth(int width) { this.cmsWidth = width; return this; }
        public Builder cmsDepth(int depth) { this.cmsDepth = depth; return this; }
        public Builder onHotKey(Consumer<String> cb) { this.onHotKey = cb; return this; }
        public Builder onCoolDown(Consumer<String> cb) { this.onCoolDown = cb; return this; }

        public HotKeyDetector build() {
            this.bucketIntervalMs = windowUnit.toMillis(windowSize) / bucketCount;
            return new HotKeyDetector(this);
        }
    }
}
