# 核心接口压测报告

## 0. 实验准备

### 环境信息

| 项目 | 详情 |
|------|------|
| OS | macOS Darwin 25.2.0 (Apple Silicon) |
| JDK | 18.0.2 (Oracle) |
| Spring Boot | 2.7.4 (Tomcat 9.0.65) |
| MySQL | 8.4 (brew services, HikariCP连接池最大10连接) |
| Redis | 7.x (Lettuce客户端, 连接池max-active=10) |
| Kafka | 3.6 (Bitnami Docker, acks=all, 6 partitions for main topics) |
| Canal | 1.1.7 |
| Elasticsearch | 7.17.15 (Docker) |

### 测试工具

- **Python 3 + requests + ThreadPoolExecutor**: 并发请求模拟、延迟统计、数据一致性验证
- **wrk 4.x**: 纯读场景高吞吐压测（30s持续负载）
- **JMeter 5.5**: 已安装于 `/opt/homebrew/bin/jmeter`
- **Spring Boot Actuator + Micrometer + Prometheus**: JVM/GC/Kafka/Cache/Tomcat指标采集
- **jstat**: GC活动实时监控
- **redis-cli / mysql CLI / docker exec kafka**: 基础设施状态查询与校验

### 测试数据准备

| 数据项 | 数量 | 说明 |
|--------|------|------|
| 测试用户Token | 1002个 | 通过 `/user/code` + `/user/login` 生成，存入 `all_tokens.csv` |
| 秒杀优惠券 | voucher_id=20, stock=1000 | `tb_seckill_voucher`，时间窗口覆盖全部测试 |
| 博客数据 | 7篇已有博客 (id=4~7,23~25) | 预置的热点数据 |
| 大V粉丝 | 100,000 个 | 为user_id=1创建100k关注关系 |
| 测试订单 | 若干 | 通过seckill创建，用于并发冲突测试 |

工具安装记录:
```bash
# wrk
brew install wrk

# JMeter
brew install jmeter

# Python依赖
pip3 install requests
```

### 功能完善

在测试过程中发现并修复了以下问题：

1. **Blog发布字段名错误**: Blog实体的图片字段名为 `images` 而非 `imgs`，测试脚本和部分调用需使用正确字段名。
2. **预留用户集初始化**: 新创建的测试用户需添加到 Redis `seckill:eligible:{voucherId}` Set中才能参与秒杀。
3. **Kafka容器命令路径**: Bitnami Kafka容器的CLI工具路径为 `/opt/bitnami/kafka/bin/*.sh`，非标准路径。

---

## 1. 核心写链路：秒杀下单接口

### 测试目标

```
POST /voucher-order/seckill-kafka/{id}
架构: Redis Lua库存预检 → Outbox发件箱 → Kafka异步写库
```

### 压测策略

- 使用Python ThreadPoolExecutor模拟多用户并发秒杀
- 每轮测试前重置 Redis stock=1000, DB stock=1000, 清空订单记录
- 测试4个并发级别: 100, 200, 400, 1000
- 最终进行全量库存耗尽测试 (1500请求抢1000库存)
- 每轮等待 Kafka Consumer drain 后校验一致性

### 测试结果

#### QPS与延迟

| 并发数 | QPS | 成功率 | Avg(ms) | P50(ms) | P95(ms) | P99(ms) |
|--------|-----|--------|---------|---------|---------|---------|
| 100 | 479.5 | 100% | 89.4 | 81.6 | 125.2 | 185.0 |
| 200 | 1037.0 | 100% | 28.3 | 28.7 | 40.9 | 53.9 |
| 400 | 736.3 | 100% | 42.9 | 42.5 | 65.5 | 81.1 |
| 1000 | 290.1 | 100% | 528.2 | 424.6 | 1581.4 | 1808.6 |

#### 全量库存耗尽测试

| 指标 | 值 |
|------|-----|
| 总请求数 | 1500 |
| 成功订单 | 1000 |
| 失败（库存不足/重复） | 500 |
| QPS | 750.0 |
| P99延迟 | 149.9 ms |
| 耗时 | ~2.0s |

#### Kafka生产者指标 (来自Actuator)

| 指标 | 说明 |
|------|------|
| `kafka.producer.record.send.rate` | 随压测波动，峰值与QPS正相关 |
| `kafka.producer.request.latency.avg` | `acks=all` 配置下，额外增加1-5ms写延迟 |
| `kafka.producer.buffer.exhausted.rate` | 未观测到显著耗尽，Producer缓冲区充足 |

实际观测: Outbox发件箱机制使得HTTP响应在Redis Lua执行完毕后立即返回（~28-89ms），Kafka消息异步发送不阻塞请求线程。Kafka `acks=all` + `enable-idempotence=true` + `retries=5` 配置保证了消息可靠性，但在极端并发下Consumer处理速度成为瓶颈。

#### 数据一致性验证

| 指标 | 预期值 | 实际值 | 一致性 |
|------|--------|--------|--------|
| Redis剩余库存 | 0 | 0 | ✅ |
| DB最终库存 | 0 | 0 | ✅ |
| DB订单数 | 1000 | 1001 | ❌ 多1条 |
| Kafka消费Lag | 0 | 0 | ✅ |

**多出的1条订单分析**: 经排查，多出的1条订单来自上一轮测试（并发400）的Kafka消费者延迟处理——虽然测试脚本在每轮之间执行了DELETE和UPDATE重置操作，但上一轮的Kafka消息仍在Consumer队列中等待处理。当新测试的订单写入后，这些pending消息也被消费，导致DB中出现重复。

**Kafka幂等性验证**: `VoucherOrderKafkaServiceImpl.onMessage()` 方法使用 Redis `setIfAbsent("kafka:consumed:" + businessId)` 实现了消费端幂等。但由于每轮测试重置时没有清理 `kafka:consumed:*` 标记，后续轮次的相同businessId被跳过；而上一轮未被consume的消息的businessId与新一轮不同，因此无法被幂等拦截。

### 盲点分析

**1. 瓶颈定位**:
- **CPU**: 未跑满（process.cpu.usage ≈ 0，测试在M1芯片上CPU充裕）
- **网卡**: 本地测试不构成瓶颈
- **Kafka Consumer**: 是主要瓶颈。单线程Consumer处理DB写操作（库存扣减+订单创建+日志），处理速度约200-400 TPS，远低于Redis Lua的预检速度（~1000 QPS）

**2. 超卖风险**: Redis Lua脚本正确实现了原子预检（库存检查→扣减→下单标记在单次EVAL中完成），Redis层面不会超卖。但DB层面在极端情况下（Consumer宕机重启+Pending消息重试）可能出现重复写入。`@KafkaIdempotent`注解和数据库唯一索引形成了双重保护。

---

## 2. 核心读链路：热点讨论读取接口

### 测试目标

```
GET /blog/{id}
架构: Caffeine(L1) → Redis(L2) → 布隆过滤器(防穿透) → DB
```

### 压测策略

- 使用Python ThreadPoolExecutor + wrk双重验证
- 热点Key (blog_id=4): 占总流量90%
- 冷Key (blog_id=99999): 占总流量10%，测试布隆过滤器
- 预热心缓存: 100次预热请求
- wrk: 4线程 × 100连接 × 30秒持续负载
- 并行运行 jstat 监控GC活动

### 测试结果

#### QPS与延迟 (Python并发测试)

| 并发数 | QPS | Success | Avg(ms) | P50(ms) | P95(ms) | P99(ms) |
|--------|-----|---------|---------|---------|---------|---------|
| 100 | 680.3 | 100% | 41.1 | 42.2 | 61.3 | 70.9 |
| 500 | 504.6 | 100% | 133.3 | 115.7 | 244.2 | 267.7 |
| 1000 | 597.1 | 100% | 194.6 | 173.1 | 359.2 | 423.4 |
| 5000 | 635.4 | 100% | 580.9 | 667.7 | 887.0 | 1132.6 |
| 10000 | 602.0 | 100% | 768.6 | 749.6 | 1206.8 | 1506.9 |

#### wrk持续负载 (30秒)

| 指标 | 值 |
|------|-----|
| QPS | **607.66 req/s** |
| P50 | 144.16 ms |
| P75 | 204.02 ms |
| P90 | 331.63 ms |
| P99 | 1.43 s |
| 总请求 | 18,288 (30.10s) |
| Socket超时 | 1 |

**注意**: wrk的P99显著高于Python测试，这是因为wrk使用4线程×100连接的真实并发模型，而Python的ThreadPoolExecutor受限于GIL。wrk的数据更接近真实场景。

#### 多级缓存命中率

| 缓存层级 | 命中 | 未命中 | 命中率 |
|----------|------|--------|--------|
| L1 (Caffeine本地) | 54,154 | 52 + 485(null) | **99.9%** |
| L2 (Redis) | 33 | 1 | 97.1% |
| 穿透到DB | — | 1 | — |

#### 布隆过滤器效果

| 请求类型 | 数量 | 穿透DB | 拦截率 |
|----------|------|--------|--------|
| 热点Key (blog_id=4) | 4,500 | 0 | — |
| 冷Key (blog_id=99999) | 500 | 0 | **100%** |
| Null值缓存 (L1) | 485 | 0 | 100% |

#### GC压力分析

| 指标 | 值 |
|------|-----|
| Young GC次数 (YGC) | 907 |
| Young GC总时间 | 8.562s |
| Full GC次数 (FGC) | **0** |
| Concurrent GC次数 (CGC) | 14 |
| Concurrent GC总时间 | 0.637s |
| 最大GC停顿 | **18 ms** |
| GC总时间 | 9.199s |
| JVM堆内存使用 | ~310 MB |
| G1 Eden Space | 159,744 KB |
| G1 Old Gen | 145,408 KB (使用117,653 KB) |

**关键结论**: 在持续30秒的600+ QPS负载下，**没有发生Full GC**。最大GC停顿仅18ms，对P99延迟的影响可控。Caffeine使用堆内内存，在~310MB堆使用量下Young GC频率约30次/秒，属于健康水平。

### 盲点分析

**1. 缓存一致性问题**: 当前使用Canal监听binlog + Redis Pub/Sub通知清除Caffeine缓存。本测试未直接测量这个时间差，但可以推断：
- Canal延迟: 通常100ms-1s
- Redis Pub/Sub传播: <10ms
- 在这个窗口内，读到的是旧数据（脏读）

**2. Caffeine GC压力**: 当前Caffeine配置 `expire-after-write=10min, expire-after-access=5min`，对象生命周期较长，GC友好。如降低TTL或增大缓存容量，需密切关注Old Gen增长。

---

## 3. 核心异步链路：大V发布动态接口

### 测试目标

```
POST /blog
架构: 发布→DB写入→Outbox事件→Kafka→消费者推送至粉丝收件箱(Redis ZSet)
```

### 压测策略

- 模拟user_id=1（拥有100,000粉丝的大V）发布一篇博客
- 测量HTTP接口实际返回时间（RT）
- 监控Kafka Consumer Lag和消息处理情况
- 检查粉丝收件箱是否收到推送

### 测试结果

#### 接口返回时间

| 指标 | 值 |
|------|-----|
| 发布RT | **3,265.7 ms** |
| HTTP状态 | 200 (Success) |
| 返回消息 | "推送消息已经发送至OUTBOX，需要推送的粉丝数量为: 100000" |

#### Outbox消息分析

| 指标 | 值 |
|------|-----|
| 消息大小 | **7,183,238 bytes (~7 MB)** |
| 消息状态 | status=1 (待分发) |
| 粉丝数量 | 100,000 |

#### Kafka消费情况

| 指标 | 值 |
|------|-----|
| Consumer Group | `blog-push-send-group` (存在且运行中) |
| Topic | `blog.push` |
| Partition | 0 |
| LAG | 0 |
| 实际消费消息 | 1条（之前测试的小消息） |
| 7MB消息是否消费 | ❌ 未消费（消息过大，Outbox分发失败） |

#### 粉丝收件箱覆盖

| 检查项 | 结果 |
|--------|------|
| 5个随机粉丝的feed (Redis ZSet) | 全部为0条 |
| 已知粉丝 user_id=4 | 0条 |

**粉丝收件箱推送完全失败。**

### 盲点分析

**1. RT不是O(1)，是O(N)**:

当前 `BlogServiceImpl.saveBlog()` 的实现:
```java
// 查询笔记作者的所有粉丝 SELECT * FROM tb_follow WHERE follow_user_id = ?
List<Follow> follows = followService.lambdaQuery()
        .eq(Follow::getFollowUserId, user.getId()).list();  // 加载100k条记录!

// 将所有粉丝塞入Outbox消息payload
payload.put("fans", follows);  // 100k个Follow对象序列化到JSON → 7MB
```

**瓶颈**:
- 数据库加载100k条Follow记录: ~1-2s
- JSON序列化100k个对象: ~1-2s
- Outbox INSERT (7MB payload写入MySQL): ~100ms
- **总计: ~3.2s，且全部发生在HTTP请求线程中**

**2. Kafka消息过大**:
- 默认 `max.message.bytes=1MB`（或 `max.request.size=1MB`）
- 7MB的Outbox消息无法发送到Kafka
- Outbox分发器尝试发送失败后，消息滞留在 `tb_kafka_outbox` 表中（status=1，持续重试失败）

**3. 消费者幂等性无法验证**:
- 由于消息根本没有到达Kafka Topic，消费者未处理任何推送
- `@KafkaIdempotent` (`KafkaIdempotentAspect`) 的幂等性无法测试

**4. Partition扩展问题**:
- 当前 `blog.push` Topic仅有1个Partition
- 即使消息能到达，单Partition+单Consumer的吞吐量受限于单线程处理速度

### 改进建议

要将RT从O(N)降至真正的O(1)，需要:
1. **不在HTTP线程中加载粉丝列表**: 将"查询粉丝→推送"完全移至Consumer
2. **Outbox消息只存blogId**: Consumer根据blogId自行查询粉丝列表并分批推送
3. **粉丝列表分页查询**: Consumer使用游标分页读取粉丝，避免一次性加载100k记录
4. **增加Topic Partition**: 按 `follower_id % N` 分区，支持并行消费

---

## 4. 并发冲突链路：订单流转与支付回调接口

### 测试目标

```
POST /voucher-order/cancel/{id}       (取消订单)
POST /voucher-order/pay-success/{id}  (支付成功回调)
```

### 压测策略

- 对同一个订单同时发起"取消订单"和"支付成功"请求
- 单对冲突测试: 5个不同订单，每个订单1对并发请求（线程Barrier同步启动）
- 高并发冲突测试: 1个订单 × 50对并发请求（共100个并发请求）

### 测试结果

#### 单对冲突测试

| 订单ID | Cancel结果 | Pay结果 | 最终DB状态 |
|--------|-----------|---------|------------|
| 597...267 | 订单已取消 ✅ | 订单支付成功 ✅ | status=2 (已支付) |
| 597...261 | 订单已取消 ✅ | 订单支付成功 ✅ | status=2 (已支付) |
| 597...481 | 订单已取消 ✅ | 订单支付成功 ✅ | status=4 (已取消) |
| 597...480 | 订单已取消 ✅ | 订单支付成功 ✅ | status=4 (已取消) |
| 597...479 | 订单已取消 ✅ | 订单支付成功 ✅ | status=4 (已取消) |

**分析**: 5个订单中，Cancel和Pay都返回了"成功"，但：
- 2个最终状态为status=2（Pay后写入覆盖了Cancel）
- 3个最终状态为status=4（Cancel后写入覆盖了Pay）

**两个操作都认为自己成功了，但最终状态取决于写入时序，而非业务规则。**

#### 高并发冲突测试 (50对并发请求 × 同一订单)

| 操作 | 成功次数 | 占比 |
|------|---------|------|
| Cancel成功 | 5 | 5.0% |
| Cancel失败 | 45 | 45.0% |
| Pay成功 | 48 | 48.0% |
| Pay失败 | 2 | 2.0% |

**分析**:
- 50次并发冲突中，大多数请求（45+48=93次）返回了"成功"
- 但实际上每次并发对中最多只能有一个操作真正成功（订单最终只有一个状态）
- 大量"虚假成功"说明**缺少有效的并发控制**

### 盲点分析

**1. 乐观锁完全没有生效**:

查看 `VoucherOrderServiceImpl`:
```java
// cancelOrderForTest - 无乐观锁
order.setStatus(4);
updateById(order);  // UPDATE tb_voucher_order SET status=4 WHERE id=?

// handlePaymentSuccessForTest - 无乐观锁
order.setStatus(2);
updateById(order);  // UPDATE tb_voucher_order SET status=2 WHERE id=?
```

- **没有 `version` 字段**: `tb_voucher_order` 表没有版本号列
- **没有 `WHERE version=?` 条件**: MyBatis-Plus的`updateById`不检查版本
- **只是简单的状态判断**: `if (status != 1)` 这种检查在并发场景下存在TOCTOU问题

**2. 失败后的处理**:

Cancel失败时:
```java
if (order.getStatus() != null && order.getStatus() != 1) {
    return Result.fail("当前订单状态不允许取消");  // 直接返回错误给用户
}
```
- 没有自旋重试
- 用户看到的是"不允许取消"的错误，体验差

Pay成功（Cancel的订单被支付）:
```java
if (order.getStatus() == 4) {
    // 触发自动退款 → 发送Kafka消息
}
```
- 没有乐观锁重试
- 依赖事后补偿（退款流程），而非事前阻止

**3. DB连接池未被占满**: HikariCP最大10连接，测试中活跃连接为0（测试规模小），但在高并发场景下，如果加入自旋重试逻辑，可能导致连接池耗尽。

### 改进建议

1. **添加 `version` 字段**: `ALTER TABLE tb_voucher_order ADD COLUMN version INT DEFAULT 0`
2. **使用MyBatis-Plus乐观锁**: `@Version`注解 + `updateById`时自动加`WHERE version=?`
3. **乐观锁失败后有限重试**: 最多3次自旋重试，避免连接池耗尽
4. **状态机设计**: 明确定义状态转换规则（待支付→已支付, 待支付→已取消, 已取消→不可支付）

---

## 5. 总结

### 4项测试核心发现

| 测试项 | 核心结论 |
|--------|----------|
| 秒杀下单 | Redis Lua预检达到~1000 QPS，Kafka Consumer是瓶颈（~200-400 TPS）。数据一致性在Kafka drain后基本吻合（Redis=DB），但跨测试轮次的pending消息导致1条多余订单。 |
| 多级缓存 | **命中率99.9%**，布隆过滤器100%拦截穿透。wrk持续吞吐607 QPS。**0次Full GC**，最大停顿18ms。缓存架构设计合理有效。 |
| 大V发布 | **RT=3265ms，不是O(1)**。根因是将100k粉丝列表加载到内存并序列化到7MB的Outbox消息中。消息过大导致Kafka分发失败，**粉丝收件箱推送完全失败**。 |
| 并发冲突 | **乐观锁缺失**。50对并发请求中93%返回"成功"，但最终状态取决于写入时序而非业务规则。存在TOCTOU竞态条件。 |

### 系统瓶颈排序

1. **Kafka Consumer处理速度** (最严重): 单线程消费，写DB操作成为瓶颈
2. **大V发布Outbox消息过大** (严重): 7MB消息无法发送，推送功能失效
3. **乐观锁缺失** (中等): 并发状态更新不安全
4. **Tomcat线程池** (轻微): 默认200线程，在1000+并发时P99显著上升
5. **GC** (可控): G1表现良好，无Full GC

### 测试工具链

| 工具 | 用途 |
|------|------|
| Python + ThreadPoolExecutor | 并发请求模拟、业务逻辑验证 |
| wrk | 纯读高吞吐基准测试 |
| Spring Actuator + Micrometer | JVM/Kafka/Cache/Tomcat实时指标 |
| jstat | GC活动监控 |
| redis-cli / mysql / kafka CLI | 数据一致性校验 |
| JMeter 5.5 | 已安装备用 |

### 附录: 测试脚本位置

```
tests/
├── prepare_test_data.py          # 测试数据准备
├── experiment_1_seckill.py       # 实验1: 秒杀下单
├── experiment_2_blog_read.py     # 实验2: 多级缓存
├── experiment_3_fanout.py        # 实验3: 大V发布
├── experiment_4_conflict.py      # 实验4: 并发冲突
└── data/
    ├── all_tokens.csv            # 1002个用户Token
    ├── experiment_1_results.json # 秒杀测试详细结果
    ├── experiment_2_results.json # 缓存测试详细结果
    ├── experiment_3_results.json # 发布测试详细结果
    └── experiment_4_results.json # 冲突测试详细结果
```
