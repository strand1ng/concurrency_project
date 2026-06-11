package com.hmdp.cache;

import java.util.concurrent.TimeUnit;

public class CacheOptions {
    private final long redisTtlSeconds;
    private final long localTtlSeconds;
    private final long nullValueTtlSeconds;
    private final boolean enablePenetrationGuard;
    private final boolean enableBreakdownGuard;
    private final boolean enableAvalancheGuard;
    private final boolean enableLogicalExpire;
    private final long logicalExpireSeconds;
    private final boolean enableStats;
    private final long lockWaitTimeMs;

    private CacheOptions(Builder builder) {
        this.redisTtlSeconds = builder.redisTtlSeconds;
        this.localTtlSeconds = builder.localTtlSeconds;
        this.nullValueTtlSeconds = builder.nullValueTtlSeconds;
        this.enablePenetrationGuard = builder.enablePenetrationGuard;
        this.enableBreakdownGuard = builder.enableBreakdownGuard;
        this.enableAvalancheGuard = builder.enableAvalancheGuard;
        this.enableLogicalExpire = builder.enableLogicalExpire;
        this.logicalExpireSeconds = builder.logicalExpireSeconds;
        this.enableStats = builder.enableStats;
        this.lockWaitTimeMs = builder.lockWaitTimeMs;
    }

    public static Builder builder() {
        return new Builder();
    }

    public long getRedisTtlSeconds() { return redisTtlSeconds; }
    public long getLocalTtlSeconds() { return localTtlSeconds; }
    public long getNullValueTtlSeconds() { return nullValueTtlSeconds; }
    public boolean isEnablePenetrationGuard() { return enablePenetrationGuard; }
    public boolean isEnableBreakdownGuard() { return enableBreakdownGuard; }
    public boolean isEnableAvalancheGuard() { return enableAvalancheGuard; }
    public boolean isEnableLogicalExpire() { return enableLogicalExpire; }
    public long getLogicalExpireSeconds() { return logicalExpireSeconds; }
    public boolean isEnableStats() { return enableStats; }
    public long getLockWaitTimeMs() { return lockWaitTimeMs; }

    public static class Builder {
        private long redisTtlSeconds = TimeUnit.MINUTES.toSeconds(30);
        private long localTtlSeconds = TimeUnit.MINUTES.toSeconds(5);
        private long nullValueTtlSeconds = TimeUnit.MINUTES.toSeconds(2);
        private boolean enablePenetrationGuard = true;
        private boolean enableBreakdownGuard = true;
        private boolean enableAvalancheGuard = true;
        private boolean enableLogicalExpire = false;
        private long logicalExpireSeconds = 600;
        private boolean enableStats = true;
        private long lockWaitTimeMs = 100;

        public Builder redisTtl(long duration, TimeUnit unit) {
            this.redisTtlSeconds = unit.toSeconds(duration);
            return this;
        }

        public Builder localTtl(long duration, TimeUnit unit) {
            this.localTtlSeconds = unit.toSeconds(duration);
            return this;
        }

        public Builder nullValueTtl(long duration, TimeUnit unit) {
            this.nullValueTtlSeconds = unit.toSeconds(duration);
            return this;
        }

        public Builder enablePenetrationGuard(boolean v) { this.enablePenetrationGuard = v; return this; }
        public Builder enableBreakdownGuard(boolean v) { this.enableBreakdownGuard = v; return this; }
        public Builder enableAvalancheGuard(boolean v) { this.enableAvalancheGuard = v; return this; }

        public Builder enableLogicalExpire(boolean v) { this.enableLogicalExpire = v; return this; }

        public Builder logicalExpireSeconds(long seconds) {
            this.logicalExpireSeconds = seconds;
            return this;
        }

        public Builder enableStats(boolean v) { this.enableStats = v; return this; }

        public Builder lockWaitTimeMs(long ms) {
            this.lockWaitTimeMs = ms;
            return this;
        }

        public CacheOptions build() {
            if (redisTtlSeconds <= 0) throw new IllegalArgumentException("redisTtl must be > 0");
            if (nullValueTtlSeconds >= redisTtlSeconds) throw new IllegalArgumentException("nullValueTtl must be < redisTtl");
            return new CacheOptions(this);
        }
    }
}
