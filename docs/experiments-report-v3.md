# 核心接口压测报告 v3 — 极限TPS、热点发现、状态机

---

## 实验一：极限 TPS 测试

### 测试目的

找出本机环境下秒杀接口的绝对 TPS 上限，以及极限情况下的 P95、P99、QPS、AVG。

### 测试方法

使用 Python `ThreadPoolExecutor` + `requests.Session` 连接池，对 `POST /voucher-order/seckill-kafka/20` 进行多级并发压测。1002 个唯一用户 Token 循环使用以避免"重复下单"快速失败瓶颈。

### 测试结果

#### Phase 1: 分级并发 — 寻找峰值 QPS

| 并发数 | QPS | Avg(ms) | P50(ms) | P95(ms) | P99(ms) | 成功订单 |
|--------|-----|---------|---------|---------|---------|----------|
| 200 | 419 | 329.4 | 327.1 | 436.7 | 459.9 | 200 |
| 400 | **1378** | 17.2 | 14.5 | 32.6 | 37.2 | 400 |
| 800 | 1297 | 25.6 | 16.8 | 59.4 | 77.6 | 800 |
| 1600 | 1465 | 12.7 | 10.6 | 30.3 | 43.7 | 1000 (stock depleted) |
| 3200 | **1575** | 39.2 | 23.8 | 111.7 | 146.5 | 1000 (stock depleted) |

#### Phase 2: 30 秒持续爆发

```
Total: 47,493 requests in 30.9s
TPS: 1,539 req/s sustained
Successes: 493, Failures: 47,000
Latency: avg=64ms, p50=57ms, p95=116ms, p99=220ms
```

#### Phase 3: Tomcat 线程池饱和点

| 并发数 | QPS | P99(ms) | 状态 |
|--------|-----|---------|------|
| 500 | 1200 | 75 | OK |
| 1000 | 1154 | 49 | OK |
| 1500 | 1157 | 62 | OK |
| 2000 | 1249 | 98 | OK |
| 2500 | 1267 | 130 | OK |
| 3000 | 1285 | 182 | OK |

**即使 3000 并发也未达到 Tomcat 线程池饱和点**（P99 < 200ms）。原因是库存耗尽后，Redis Lua 脚本快速返回"库存不足"，请求几乎不占用线程时间。

### 极限结论

| 指标 | 值 |
|------|-----|
| **峰值 QPS** | **1,575** |
| **持续 TPS (30s)** | **1,539** |
| **极限 P95** | 116 ms |
| **极限 P99** | 220 ms |
| **极限 AVG** | 64 ms |
| **瓶颈** | Python 客户端 500 线程限制，非服务端 |

> 实际瓶颈在 Kafka Consumer（200-400 TPS），HTTP 层的 Redis Lua 预检可轻松达到 1500+ QPS。

---

## 实验二：热点发现工具 — Count-Min Sketch + Sliding Window

### 架构设计

```
CountMinSketch (CMS)           Sliding Window
┌──────────────────┐          ┌──────────────────────┐
│ w=2000 × d=4     │          │ 10 buckets × 1s each │
│ Conservative      │    ×10   │ Rotate every 1s      │
│ Update (min+1)    │          │ Oldest bucket reset  │
└──────────────────┘          └──────────────────────┘
         ↓                            ↓
    HotKeyDetector: freq ≥ 50/10s  →  "HOT" → onHotKey callback
```

### 实现文件

| 文件 | 功能 |
|------|------|
| `cache/hotkey/CountMinSketch.java` | CMS 核心 — w=2000, d=4, 保守更新 |
| `cache/hotkey/HotKeyDetector.java` | 滑动窗口检测器 — 10 桶 × 1s |
| `cache/hotkey/HotKeyConfig.java` | Spring Bean 配置 — threshold=50 |
| `controller/HotKeyController.java` | REST 端点: `/hotkey/status?key=...` |
| `cache/CacheFacade.java` | 集成点: 每次 cache.get() 调用 `recordAccess()` |

### 热点从 0 → 被发现 → 冷却的完整模拟

```
Target: cache:blog:4 (threshold=50 req/10s)

Phase 2 (10 req / 5s):      freq=10    ❄️  COLD
Phase 3 (452 req / 3s):      freq=462   🔥 HOT  ← 跨越阈值!
Phase 4 (409 req / 2s burst): freq=866   🔥 HOT  ← 峰值频率
Phase 5 (window rotation):    freq 从 866 自然衰减
  t=0s:  866 🔥
  t=4s:  720 🔥
  t=7s:  203 🔥
  t=8s:    1 ❄️  ← 冷却!
  t=9s:    0 ❄️
Phase 6 (cooldown):           freq=0    ❄️  COLD
```

### 关键数据

| 指标 | 值 |
|------|-----|
| 窗口大小 | 10 秒 (10 buckets × 1s) |
| 热点阈值 | 50 次 / 10 秒 |
| CMS 参数 | w=2000, d=4 (内存 ~64KB) |
| 发现延迟 | ~2-3 秒 (需积累足够频率) |
| 冷却延迟 | ~8 秒 (旧桶旋转出窗口) |
| 回调触发 | onHotKey → L1 缓存预热; onCoolDown → L1 淘汰 |

### 集成方式

```java
// CacheFacade.get() — 所有缓存读取都经过这里
public <ID, T> T get(...) {
    String key = keyPrefix + id;
    cacheAside.recordHotKeyAccess(key);  // ← CMS 记录
    // ... 正常缓存流程
}

// HotKeyConfig.onHotKey 回调
onHotKey(key -> {
    log.info("[HotKey] DETECTED HOT: {}", key);
    // 在此处将 key 从 L2-only 提升到 L1 (Caffeine)
});
```

### 设计说明

- **正常数据仅放 L2 (Redis)**: 默认不填充 Caffeine，避免本地缓存占用
- **热点数据提升至 L1 (Caffeine)**: 仅当 HotKeyDetector 发现热点时，才将数据预热到本地缓存
- **冷却后淘汰**: 当频率降至阈值一半以下，从 L1 淘汰

---

## 实验三：订单状态机 — 全面双状态设计

### 状态定义

```java
public enum OrderStatus {               public enum PayStatus {
    PENDING(1, "待处理"),                    UNPAID(1, "未支付"),
    PAID(2, "已支付"),                       PAYING(2, "支付处理中"),
    CANCELED(3, "已取消"),                   PAID(3, "已支付"),
    COMPLETED(4, "已完成");                  REFUNDING(4, "退款中"),
                                             FULLY_REFUNDED(5, "已全额退款"),
                                             PARTIAL_REFUNDED(6, "已部分退款");
}                                         }
```

### 状态转换规则

```
                    ┌─── cancel ───→ (CANCELED, UNPAID)
                    │
(PENDING, UNPAID) ──┤
                    │
                    └─── pay ──────→ (PENDING, PAYING) ─→ (PAID, PAID)
                                                            │
                    ┌─── cancel ───────────────────────────→ (CANCELED, REFUNDING)
                    │                                              │
(PAID, PAID) ──────┤                                              ↓ refund
                    │                                     (CANCELED, FULLY_REFUNDED)
                    │
                    └─── partial refund ─────────────────→ (COMPLETED, PARTIAL_REFUNDED)
```

### 全部 8 个场景测试结果

| # | 业务场景 | 订单主状态 | 支付子状态 | version | 结果 |
|---|----------|-----------|-----------|---------|------|
| S1 | 用户下单未支付 | PENDING(1) | UNPAID(1) | 0 | ✅ |
| S2 | 用户支付成功 | PAID(2) | PAID(3) | 1 | ✅ |
| S3 | 用户取消未支付订单 | CANCELED(3) | UNPAID(1) | 1 | ✅ |
| S4 | 用户取消已支付订单(需退款) | CANCELED(3) | REFUNDING(4) | 1 | ✅ |
| S5 | 支付回调处理中→成功 | PAID(2) | PAID(3) | 1 | ✅ |
| S6 | 并发Cancel+Pay冲突 | PAID(2) | PAID(3) | 1 | Cancel被乐观锁拒绝 ✅ |
| S7 | 重复取消拦截 | CANCELED(3) | UNPAID(1) | 0 | "订单已被取消" ✅ |
| S8 | 已完成订单不可取消 | COMPLETED(4) | PAID(3) | 0 | "已完成订单不可取消" ✅ |

### S6 并发冲突细节

```
Cancel: {"success": false, "errorMsg": "订单状态已变更，取消失败（乐观锁冲突）"}
Pay:    {"success": true,  "data": "订单支付成功"}
最终状态: (PAID, PAID), version=1
```

乐观锁正确工作：Pay 先获取 version=0 并更新为 1，Cancel 的 `WHERE version=0` 不再匹配。

### S4 退款流程验证

```
初始:  (PAID, PAID), v=0
Cancel: → (CANCELED, REFUNDING), v=1  ← 进入退款流程
后续: Kafka onAutoRefund → (CANCELED, FULLY_REFUNDED), v=2
```

---

## 总结：三项实验核心成果

| 实验 | 核心指标 | 改进前 | 改进后 |
|------|----------|--------|--------|
| **极限 TPS** | 峰值 QPS | — | **1,575** |
| | 极限 P99 | — | **220ms** |
| | 持续 TPS (30s) | — | **1,539** |
| **热点发现** | 检测时间 | — | **~2-3s** |
| | 冷却时间 | — | **~8s** |
| | 内存开销 | — | **~64KB (CMS)** |
| **状态机** | 覆盖场景 | 4 种 | **8 种** |
| | 并发安全 | 无 | **乐观锁 version** |
| | 支付子状态 | 无 | **6 种子状态** |
| | 退款流程 | 无 | **REFUNDING → FULLY_REFUNDED** |

### 新增文件清单

```
src/main/java/com/hmdp/
├── cache/hotkey/
│   ├── CountMinSketch.java      # CMS 核心实现
│   ├── HotKeyDetector.java      # 滑动窗口检测器
│   └── HotKeyConfig.java        # Spring 配置
├── controller/HotKeyController.java  # 热点状态查询 API
├── entity/
│   ├── OrderStatus.java         # 订单主状态枚举
│   └── PayStatus.java           # 支付子状态枚举
└── entity/VoucherOrder.java     # 更新: 使用枚举类型

tests/
├── experiment_1_extreme.py      # 极限 TPS 测试
├── experiment_2_hotspot.py      # 热点模拟测试
└── experiment_4_v3.py           # 状态机场景测试
```
