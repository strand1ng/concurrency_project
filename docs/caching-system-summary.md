# 企业级多级缓存系统

> 从 11 个零散类重构为四大策略 + 自动同步的架构，覆盖 Cache-Aside、Read-Through、Write-Through、Write-Behind 全模式。

---

## 架构一览

```
业务层 (Shop / Blog / Voucher / VoucherOrder)
    │
    ▼
┌─────────────────────────────────────────────────┐
│  CacheFacade  (统一门面，组合四大策略)              │
│                                                  │
│  ┌──────────────┐  ┌──────────────┐              │
│  │ CacheAside   │  │ ReadThrough  │  最终一致     │
│  │ +DoubleDelete│  │ +逻辑过期     │              │
│  └──────────────┘  └──────────────┘              │
│  ┌──────────────┐  ┌──────────────┐              │
│  │ WriteThrough │  │ WriteBehind  │  强一致 /     │
│  │ +CAS版本控制  │  │ +批量异步刷DB │  最终一致     │
│  └──────────────┘  └──────────────┘              │
│                                                  │
│  L1: Caffeine (10k max, 5min TTL)                │
│  L2: Redis                                      │
│  L3: MySQL                                      │
└─────────────────────────────────────────────────┘
    │                    │
    ▼                    ▼
┌──────────────┐  ┌──────────────────┐
│ CanalEvict   │  │ PubSubSyncConfig │
│ binlog→淘汰  │  │ 跨节点L1广播      │
└──────────────┘  └──────────────────┘
    │                    │
    ▼                    ▼
  MySQL binlog      Redis Pub/Sub
```

---

## 核心设计决策

### 1. 为什么四大策略而非一个万能类

旧版 `CacheServiceImpl` 把 Cache-Aside、互斥锁、逻辑过期、读写穿透全部揉在一个 350 行类里——不改动则矣，一改牵全身。重构后每个策略独立，遵循单一职责：

| 策略 | 一致性 | 一句话 | 项目中的场景 |
|------|--------|--------|-------------|
| **CacheAsideStrategy** | 最终 | 读缓存→miss→查DB→回填；写DB→删缓存 | Shop 查询/更新、User 详情 |
| **ReadThroughStrategy** | 最终 | 缓存层自动穿透读 DB，逻辑过期返旧值+异步重建 | Blog 详情（热点不阻塞） |
| **WriteThroughStrategy** | 强 | 缓存+DB 同步更新，CAS 版本号防旧值覆盖 | Shop 更新（防并发脏写） |
| **WriteBehindStrategy** | 最终 | 写 Redis 立即返回，@Scheduled 每 5s 批量刷 DB | 点赞计数（合并 100 次+1 为一条 SQL） |

### 2. 为什么双层防护

**缓存穿透** → 空值哨兵：L1 用 `NULL_SENTINEL` Object，L2 用空字符串 `""`。恶意请求不存在的 id 时，第一次查 DB 返回 null，写空值缓存（TTL=2min），后续请求直接返回 null，不再击穿到 DB。

**缓存击穿** → Redisson 分布式锁 + Double Check：热点 key 过期瞬间，只有一个线程获取锁去查 DB 重建缓存，其余线程 sleep(50ms) 后重试读缓存。最多重试 3 次，超出则直接走 DB（最终兜底）。

**缓存雪崩** → TTL 随机化 ±20%：仅对 TTL > 60s 的 key 生效，避免大量 key 同时过期集体击穿 DB。

### 3. 为什么 Double Delete 而非直接删缓存

Cache-Aside 经典的并发脏读窗口：

```
T1: miss → 查 DB(A) ──────────────→ SET Redis(A) ← 脏数据！
T2: ──────────→ 更新 DB(B) → DEL Redis ──────────
```

Double Delete 在更新后 sleep(RT×2) 再删一次缓存，覆盖这个 μs 级窗口。对于读写比 1000:1 的场景，性能代价几乎为零。

### 4. 为什么逻辑过期而非物理过期

热点数据（秒杀商品详情、热门博客）物理过期后，第一个请求必须同步重建缓存——高并发下就是击穿。逻辑过期：缓存物理上永不过期（physical TTL = logical TTL + 1 day），逻辑过期后**返回旧值 + 异步重建**。用户永远不被阻塞，DB 永远不会被并发击穿。

### 5. 为什么 Canal 自动淘汰而非手动 evict

业务代码写完 DB 后手动调 `cacheService.evict()`：每个 Service 都要记住，容易漏，且与业务逻辑耦合。Canal 监听 MySQL binlog，UPDATE/DELETE 事件自动触发淘汰 + Pub/Sub 跨节点广播。业务代码零侵入，没有"忘记删缓存"的 bug。

约定优于配置：`tb_shop` → `cache:shop:`，`tb_blog` → `cache:blog:`。新增缓存实体只需在 yaml 加一行 filter，不用改 Java 代码。

### 6. 为什么 Micrometer 而非自建 CSV

旧版 `CacheMetricsLogger` 用异步线程写 CSV → 无法对接 Grafana，无法设置告警阈值。改为 Micrometer Counter/Timer 注册到 `MeterRegistry`，直接暴露 `/actuator/prometheus` 端点。Grafana 用 PromQL `rate(cache_hit_total{tier="l1"}[1m])` 即可出面板。

---

## 监控指标体系

| 指标 | 类型 | 标签 | 告警建议 |
|------|------|------|---------|
| `cache_hit_total` | Counter | `tier=l1\|l2`, `result=hit\|miss\|null_hit` | L1 hit rate < 80% 需排查 |
| `cache_get_duration_seconds` | Timer | `tier=l1\|l2\|db` | DB p99 > 50ms 告警 |
| `cache_breakdown_lock_total` | Counter | `result=acquired\|failed` | failed 持续上升 = 热点 key 击穿 |
| `cache_logical_rebuild_total` | Counter | `result=success\|failure` | failure > 0 立刻告警 |
| `cache_eviction_total` | Counter | — | 观察淘汰速率 |

---

## 项目文件结构

```
cache/
├── CacheService.java              # 接口：get / multiGet / put / evict / preheat / getMetrics
├── CacheOptions.java              # Builder 配置：TTL / 防护开关 / 逻辑过期 / 锁参数
├── CacheMetrics.java              # Micrometer Counter + Timer + Snapshot
├── CacheFacade.java               # @Service 统一门面，组合四大策略
│
├── strategy/                      # 四大策略（plain class，由 Facade 组装）
│   ├── CacheAsideStrategy.java    #   旁路缓存 + Double Delete ─ 最终一致
│   ├── ReadThroughStrategy.java   #   读穿透 + 逻辑过期 ───────── 最终一致
│   ├── WriteThroughStrategy.java  #   写穿透 + CAS 版本控制 ───── 强一致
│   └── WriteBehindStrategy.java   #   写回 + 批量异步刷 DB ────── 最终一致
│
└── sync/                          # 自动同步层
    ├── CanalEvictListener.java    #   Canal binlog → 自动淘汰 + 广播
    └── PubSubSyncConfig.java      #   Redis Pub/Sub → 跨节点 L1 淘汰
```

---

## 数据一致性格

```
                    写入延迟        一致性窗口      适用
─────────────────────────────────────────────────────────
Write-Through+CAS   同步(DB RT)     0ms            库存、金额
Cache-Aside+DD      同步(DB RT)     ~μs(覆盖窗口)  商铺、用户
Read-Through+逻辑过期 异步重建       逻辑TTL窗口     博客、秒杀页
Write-Behind        异步(5s批量)    5s             点赞、计数
Canal 淘汰          异步(~100ms)    100ms          所有写后删
Pub/Sub L1 广播     异步(~1ms)      1ms            跨节点L1
```

---

## 技术栈

```
Spring Boot 2.7  |  MyBatis-Plus 3.5  |  Redisson 3.17
Redis 7 (Lettuce) |  Caffeine 3        |  Canal 1.1
Kafka 3           |  Micrometer        |  Prometheus
```

---

## 面试可讲的核心话题

1. **"你们缓存怎么做的？"** → 四大策略分别解决不同场景，不是一招鲜。读多写少用 Cache-Aside+DoubleDelete，热点用逻辑过期，计数用 Write-Behind，强一致用 Write-Through+CAS。

2. **"缓存和 DB 不一致怎么办？"** → 三条链路：(a) 本节点内 Double Delete 覆盖并发窗口，(b) Canal binlog 异步淘汰解耦业务代码，(c) Pub/Sub 广播跨节点 L1 一致性。每条链路都有 TTL 兜底。

3. **"缓存击穿怎么处理的？"** → Redisson 分布式锁 + Double Check + 最大 3 次重试。热点数据用逻辑过期——过期了也返回旧数据，用户不被阻塞，异步线程负责重建。

4. **"怎么监控缓存效果？"** → Micrometer + Prometheus + Grafana。`cache_hit_total` 按 L1/L2 分级，`cache_get_duration` 按 tier 分桶。L1 hit rate < 80%、DB p99 > 50ms、rebuild failure > 0 分别告警。

5. **"Canal 挂了怎么办？"** → 缓存淘汰暂停，但所有 L1 有 5min TTL 自然过期，L2 有 30min TTL。最终一致，不会脏读不会雪崩。Canal 恢复后从上次 ack 位置继续消费。

6. **"为什么不用 Spring Cache 抽象？"** → Spring Cache 只有 `@Cacheable` / `@CacheEvict`，不支持多级缓存、不支持逻辑过期、不支持击穿防护、不支持 Canel 自动淘汰。标注解解决不了我们面临的问题。
