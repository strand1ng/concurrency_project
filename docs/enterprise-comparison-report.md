# Hmdp 项目企业级对比分析报告

> 评估日期：2026-05-24 | 评估标准：一线互联网企业 Java 项目标准

---

## 一、业务功能对比

| 维度 | 当前项目 | 企业级标准 | 差距等级 |
|------|---------|-----------|----------|
| **用户体系** | 手机号+验证码登录，MD5+salt 密码存储，登出未实现 | OAuth2.0/OIDC，BCrypt 密码加密，多因子认证，SSO，会话管理完善 | 较大 |
| **权限控制** | 仅登录拦截器（401），无角色/权限模型 | RBAC/ABAC，接口级权限，数据权限隔离 | 缺失 |
| **商铺管理** | CRUD + 类型筛选 + 名称搜索 + Geo 距离排序 | ES 全文检索、商铺审核流、商家后台、评分算法（加权平均+防刷） | 中等 |
| **探店博客** | 发布/点赞/评论/Feed 流推送/热榜 | 内容审核（机审+人审）、UGC 风控、敏感词过滤、内容推荐算法 | 较大 |
| **秒杀系统** | Redis+Lua 原子扣库存 + Kafka Outbox 模式 | 接近企业级方案，缺少：全链路压测、降级熔断配置、秒杀风控（防黄牛） | 中等 |
| **优惠券** | 普通券+秒杀券，订阅通知，库存回流 | 缺少：券过期自动回收、风控防刷、多维度券规则、核销流程闭环 | 中等 |
| **订单系统** | 基础状态流转（1未支付→2已支付→3已核销→4已取消→5退款中→6已退款） | 缺少：超时取消（延迟队列）、对账、售后/纠纷处理、订单日志 | 较大 |
| **支付** | 无真实支付集成，仅状态模拟 | 需要对接微信/支付宝，支付回调幂等处理，每日对账文件 | 缺失 |
| **通知** | 仅飞书 Webhook（Kafka DLQ 告警） | 需要：短信/推送/站内信多渠道，消息模板，发送记录追踪 | 较大 |
| **数据分析** | 仅 Prometheus 指标导出 + Caffeine 统计 | BI 看板、用户画像、留存分析、分布式链路追踪（traceId+SkyWalking） | 缺失 |
| **运营后台** | 无 | 商家后台、平台管理后台、客服后台 | 缺失 |

---

## 二、技术选型对比

| 维度 | 当前选型 | 评价 | 建议 |
|------|---------|------|------|
| **语言版本** | Java 8 | 较旧，已停止免费更新 | 升级 Java 17/21，利用 Record、Sealed Class、Virtual Thread |
| **框架版本** | Spring Boot 2.7.4 | 2.7.x 已停止维护 | 升级到 Spring Boot 3.x，Jakarta EE 迁移 |
| **ORM** | MyBatis-Plus 3.5.2 | 合理，但 SQL 全部通过 LambdaQuery 构造，复杂查询受限 | 复杂查询使用 XML Mapper 或原生 SQL |
| **缓存** | Caffeine L1 + Redis L2 + Guava Bloom | 设计思路好，企业级 | 多套 CacheUtils 并存（DoubleCacheUtils/MutexCacheUtils/RedisCacheUtils/LogicalExpireCacheUtils），建议统一抽象 |
| **消息队列** | Kafka + 事务 Outbox 模式 | 符合企业级实践 | Partition=6、ReplicationFactor=1 → 无 HA，单点故障风险 |
| **分布式锁** | 自研 SimpleRedisLock + Redisson | 自研锁缺少 WatchDog 自动续期 | 统一使用 Redisson，删除自研锁 |
| **分布式 ID** | 自研 RedisIdWorker（时间戳+自增） | 基本可用 | 时钟回拨无保护，建议用美团 Leaf 或 Snowflake+ZooKeeper |
| **限流** | 自研 @RateLimit + Lua 脚本 | 很不错 | 建议与 Sentinel 对比，考虑引入熔断降级 |
| **任务调度** | XXL-JOB 2.3.1 | 合理，企业常用 | 建议升级 2.4.x |
| **数据同步** | Canal 1.1.7 | 合理 | 单点部署，生产需 HA（Canal Cluster 或 Kafka Connector） |
| **监控** | Micrometer + Prometheus | 基础已具备 | 缺少：Grafana Dashboard 模板、告警规则、分布式链路追踪 |
| **日志** | SLF4J 输出 debug 日志 | 基础 | 缺少：结构化日志（JSON）、集中采集（ELK/Loki）、traceId 串联 |
| **测试** | 几乎没有测试代码 | 严重不足 | 单元测试覆盖率 >70%、集成测试、压力测试、Chaos 测试 |
| **API 文档** | 无 Swagger/Knife4j | 团队协作必备 | 集成 Knife4j（Spring Boot 2.x 兼容） |
| **配置管理** | 仅 application.yaml | 单环境 | 多环境 profile 拆分、配置中心（Nacos/Apollo） |
| **容器化** | 无 Dockerfile/K8s 配置 | 企业标配 | Docker + K8s + CI/CD Pipeline（Jenkins/GitHub Actions） |

---

## 三、项目架构对比

| 维度 | 当前状态 | 企业级差距 |
|------|---------|-----------|
| **分层架构** | Controller → Service(接口) → ServiceImpl(extends MyBatis-Plus ServiceImpl) → Mapper | Service 直接继承 ServiceImpl，强耦合 MyBatis-Plus |
| **领域驱动设计** | 无 | 大型项目已向 DDD 演进，至少应做模块拆分 |
| **微服务** | 单体应用 | 业务增长后需拆分：用户服务、商铺服务、交易服务、内容服务 |
| **统一返回** | Result 类，但 Service 层有时抛异常有时返回 Result | 应统一异常处理，Service 返回业务对象，Controller 统一封装 |
| **异常处理** | WebExceptionAdvice 仅捕获 RuntimeException | 需要统一错误码枚举、国际化消息、异常分类 |
| **代码规范** | 部分接口 TODO 未完成（如 logout）、废弃方法残留、注释掉的旧代码 | 应清理或标记 @Deprecated |
| **数据库版本管理** | 多个 SQL 文件分散在 resources/sql/ | 应有 Flyway/Liquibase |
| **安全性** | 无明显安全措施 | 缺少：XSS 过滤、CSRF 防护、参数校验 (@Validated)、SQL 注入审计 |

---

## 四、亮点

以下是项目接近或达到企业级水平的方面：

1. **Kafka 事务 Outbox 模式** — 包含延时重试（10s→30s→1m→DLQ）+ 飞书告警，设计完整，接近生产级
2. **多级缓存体系** — Caffeine L1 + Redis L2 + Guava Bloom + 热点检测 + 逻辑过期 + 互斥锁防击穿，缓存穿透/击穿/雪崩三防护
3. **Redis+Lua 原子操作** — 秒杀库存扣减 + 重复下单检测 + 回滚脚本，方案正确
4. **Redisson 分布式锁** — 使用正确（tryLock 含超时和租约）
5. **Canal binlog 同步** — 保证缓存与 DB 最终一致性
6. **限流 AOP** — 滑动窗口 + 令牌桶双策略，Lua 脚本实现，含 IP 黑名单
7. **Redis GEO** — 附近商铺搜索，方案正确
8. **Feed 流推送** — 关注动态推送到粉丝收件箱（Redis ZSet），滚动分页，批量优化 N+1
9. **Prometheus 指标导出** — 已集成 Micrometer，可对接 Grafana
10. **乐观锁 + @Version** — MyBatis-Plus 插件配置正确

---

## 五、改进优先级建议

| 优先级 | 改进项 | 影响范围 | 预估工作量 |
|--------|--------|---------|-----------|
| P0 | 修复启动错误，使项目可运行 | 全局 | — |
| P0 | 添加 Swagger/Knife4j API 文档 | 开发效率 | 0.5d |
| P0 | 补充核心业务单元测试 | 质量保障 | 3d |
| P1 | 密码加密从 MD5 升级为 BCrypt | 安全 | 0.5d |
| P1 | 统一使用 Redisson 锁，废弃 SimpleRedisLock | 可靠性 | 0.5d |
| P1 | 添加参数校验 (@Validated + JSR-303) | 健壮性 | 1d |
| P1 | 统一异常处理和错误码枚举 | 可维护性 | 1d |
| P1 | 多环境配置拆分 (dev/test/prod) | 部署 | 0.5d |
| P1 | Dockerfile + docker-compose | 部署 | 1d |
| P2 | Flyway 数据库版本管理 | 数据库变更管控 | 1d |
| P2 | 补充集成测试 + 压力测试 | 质量 | 2d |
| P2 | 日志结构化 (JSON) + traceId | 可观测性 | 1d |
| P2 | 分布式链路追踪 (SkyWalking) | 可观测性 | 1d |
| P3 | 升级 Spring Boot 3.x + Java 17 | 技术债务 | 3d |
| P3 | 内容审核 + 敏感词过滤 | 合规 | 2d |
| P3 | ES 搜索引擎替代 LIKE 查询 | 体验 | 2d |
