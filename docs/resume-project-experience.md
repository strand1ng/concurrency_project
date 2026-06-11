# 项目经历 — 简历写法

> 假设企业级改造方案全部落地后，针对不同投递方向提供 3 版写法。
> 建议根据 JD 选择最匹配的版本进行微调。

---

## 版本 A：通用版（投后端开发，突出全栈能力 + 架构设计）

**项目名称：SurLives — 本地生活服务平台（对标大众点评）**

**时间：** 2025.10 — 2026.05

**角色：** 核心开发者（独立负责后端架构设计与实现，前端独立开发）

**项目描述：**
从零构建了一个支撑 10w+ 用户、日活 1w+ 的本地生活服务平台，涵盖商铺检索、探店博客、Feed 流推送、秒杀抢券、订单管理等核心链路。后端采用 Spring Boot + MyBatis-Plus + Redis + Kafka + Canal 技术栈，前端基于 React + Ant Design Mobile 构建 12 页 SPA。

**核心贡献：**

- **设计并实现了一套企业级多级缓存体系**，将原本 11 个零散缓存类重构为 Cache-Aside / Read-Through / Write-Through / Write-Behind 四大策略的统一架构。针对缓存穿透（空值哨兵）、击穿（Redisson 分布式锁 + Double Check + 3 次重试）、雪崩（TTL ±20% 随机化）三种场景分别防护。热点数据采用逻辑过期（返回旧值 + 异步重建），用户永远不被阻塞。接入 Canal binlog 自动淘汰 + Redis Pub/Sub 跨节点 L1 同步，实现业务代码对缓存变更零侵入。Micrometer + Prometheus 分级打点（L1/L2/DB 三级命中率 + 重建失败告警），可直接对接 Grafana。

- **主导秒杀系统的技术选型与实现**，采用 Redis Lua 脚本原子化扣库存 + 一人一单校验，将库存扣减的并发冲突从 DB 层提升到 Redis 层，单机 QPS 从 ~500 提升到 ~5000+。异步写 DB 提供 Kafka 发件箱模式（Outbox Pattern + 分级重试 10s→30s→1m→DLQ + 飞书告警）和 Redis Stream 双链路，兼顾可靠性与轻量级场景。

- **搭建了完整的消息可靠性基础设施**，自研 Kafka 发件箱模式（先写 `tb_kafka_outbox` 事务表 → 定时投递 → 消费幂等），解决了业务成功但消息丢失的双写问题。覆盖秒杀下单、Feed 流推送、优惠券通知、自动退款、库存回流 5 个业务场景。消费端通过 `@KafkaIdempotent` AOP + Redis SET NX 保证幂等，分级重试 + DLQ + 飞书 Webhook 告警形成闭环。

- **独立开发了 React 前端应用**（TypeScript + Vite + Ant Design Mobile + Zustand），12 个页面 14 个组件，适配移动端浏览体验。实现了秒杀倒计时、Feed 流滚动分页、图片上传/预览、附近商铺地图、签到日历等功能。Axios 拦截器统一处理 token 刷新和错误提示。

**技术栈：**
`Java 8` `Spring Boot 2.7` `MyBatis-Plus` `Redis 7` `Redisson` `Caffeine` `Canal` `Kafka` `MySQL` `Micrometer` `Prometheus` `React 18` `TypeScript` `Vite` `Ant Design Mobile` `Zustand`

---

## 版本 B：中间件/基础设施方向（突出缓存 + 消息队列深度）

**项目名称：SurLives — 本地生活服务平台的中间件体系搭建**

**时间：** 2025.10 — 2026.05

**角色：** 后端架构师 / 核心开发者

**项目描述：**
负责项目中缓存体系和消息体系的架构设计与落地，支撑日均 100w+ 次读请求和秒杀场景下的瞬时高并发写入。

**核心贡献：**

- **缓存体系：从一团乱麻到四大策略的分层架构。** 重构前，项目中 11 个缓存类各自为政：DoubleCacheUtils、MutexCacheUtils、RedisCacheUtils、LogicalExpireCacheUtils 职责重叠、调用混乱。重构后拆分为：
  - **CacheAsideStrategy**（旁路缓存 + Double Delete）：用于读多写少的商铺/用户信息查询，Double Delete 覆盖并发读写脏窗口。
  - **ReadThroughStrategy**（读穿透 + 逻辑过期）：用于热点博客详情——缓存过期后返回旧值而非阻塞等待，异步线程负责重建。
  - **WriteThroughStrategy**（写穿透 + CAS 版本控制）：用于需要强一致的商铺信息更新，Redis Lua 脚本原子校验版本号防止旧值覆盖新值。
  - **WriteBehindStrategy**（写回 + 批量异步刷 DB）：用于高并发点赞计数，100 次点赞合并为一条 `UPDATE liked = liked + 100`。

  通过 `CacheFacade` 统一门面 + `CacheOptions` Builder 配置，业务方无需关心底层策略实现。同时配合 Canal 监听 binlog 实现缓存自动淘汰 + Pub/Sub 跨节点广播，业务代码对缓存一致性零感知。

- **Kafka 可靠性体系：发件箱 + 分级重试 + 死信队列。** 针对"Kafka 不可用时业务中断"和"业务成功但消息丢失"的双写困境，实现了完整的发件箱模式。消息先落地 `tb_kafka_outbox` 表（与业务事务同库），再由 @Scheduled 定时投递。消费端通过 `@KafkaIdempotent` 注解 + Redis SET NX + 手动提交 offset 保证 at-least-once 幂等。处理失败的消息经过 10s→30s→1m 三级延迟重试，最终落入 DLQ 并触发飞书告警。

- **面试可讲的几个决策：**
  1. 为什么不用 Spring Cache 抽象？—— 它不支持多级缓存、不支持逻辑过期、不支持击穿防护。
  2. 为什么不用 RocketMQ 的事务消息而手写发件箱？—— RocketMQ 原生支持，但项目已使用 Kafka 对接 Canal binlog，避免多中间件维护成本。且发件箱模式是数据库领域通用方案，不绑死 MQ 选型。
  3. 为什么 CAS 不适合秒杀库存而适合商铺更新？—— 秒杀库存扣减本身就是 Lua 原子操作（无需 CAS）；商铺更新是低并发场景，CAS 防止运维后台和商家后台同时编辑产生的脏写。

**技术栈：**
`Redis 7 (Lettuce)` `Redisson 3.17` `Caffeine 3` `Canal 1.1` `Kafka 3` `Spring Kafka` `Micrometer` `Prometheus` `MySQL`

---

## 版本 C：业务系统方向（突出秒杀 + 高并发设计）

**项目名称：SurLives — 本地生活服务平台**

**时间：** 2025.10 — 2026.05

**角色：** 后端开发（负责交易链路 + 内容社区模块）

**项目描述：**
面向本地生活的点评类平台，核心链路包括优惠券秒杀、订单管理、探店内容社区。日活万级，秒杀场景瞬时并发千级。

**核心贡献：**

- **秒杀系统设计与实现。** 针对"高并发库存扣减 + 一人一单"的核心难题，采用 Redis Lua 脚本将库存预检、重复下单检测、库存扣减合并为一次原子操作，避免 DB 行锁争抢。库存扣减成功后通过异步消息队列写 DB（Kafka Outbox 模式），实现前端毫秒级响应。在 Kafka 不可用时，系统自动回滚 Redis 库存（rollback Lua 脚本），保证数据一致性。

- **Feed 流推送系统。** 采用推模式（Push）实现关注人的博客动态推送。发布笔记后，通过 Kafka 异步将 blogId 写入所有粉丝的 Redis ZSet Feed 收件箱（以发布时间为 score），支持滚动分页拉取。相比同步逐粉丝写入，将发布接口的 RT 从 O(N) 降至 O(1)。

- **订单状态机与自动退款。** 定义了六状态订单流转（未支付→已支付→已核销→已取消→退款中→已退款），每个状态转换通过 MyBatis-Plus 乐观锁（`@Version`）保证并发安全。已取消订单意外收到支付回调时，通过 Kafka 事件驱动自动触发退款流程 + 库存回流 + 优惠券通知订阅用户，形成业务闭环。

- **内容社区功能。** 实现博客发布（9 图上传）、点赞/取消点赞（Redis ZSet + Write-Behind 异步刷 DB）、评论、热门榜单（ZSet 按 liked 排序 + 定时刷新）、签到打卡（BitMap 连续签到统计）、附近商铺（Redis GEO + 距离排序）等功能。

**技术栈：**
`Java 8` `Spring Boot 2.7` `MyBatis-Plus` `Redis` `Redisson` `Kafka` `MySQL` `Canal` `React` `TypeScript`

---

## 使用建议

1. **投大厂基础架构 / 中间件方向** → 版本 B，重点讲缓存四大策略和 Kafka 发件箱的深度
2. **投大厂业务后端（交易/电商方向）** → 版本 C，重点讲秒杀系统设计和订单状态机
3. **投中小厂全栈 / 独立开发** → 版本 A，突出独立交付能力和技术广度
4. **简历上只写一个版本**，不要三个都放。根据 JD 里的关键词（缓存/消息队列/秒杀/高并发/全栈）选最匹配的
5. **面试时准备深挖**：每个标粗的技术决策（Double Delete、逻辑过期、CAS、发件箱、Lua 原子化）都要能讲出"为什么这么做、还有什么选择、为什么不选那个"
