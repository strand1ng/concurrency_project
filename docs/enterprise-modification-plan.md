# Hmdp 企业级改造方案报告

> 评估日期：2026-05-25 | 基准：一线互联网企业 Java 项目生产标准
> 
> 本报告以"假设当前项目需要上线服务真实用户"为出发点，逐模块给出可落地的改造方案。
> 每个改造项包含：现状、目标、具体改动、涉及文件。

---

## 一、安全防护体系

### 1.1 密码加密升级

**现状：** `PasswordEncoder` 使用 MD5 + Salt，MD5 已被认为不安全（彩虹表碰撞）。

**目标：** BCrypt / Argon2，不可逆 + 自带 Salt + 可调节计算成本。

**具体改动：**

```java
// 新建 SecurityConfig.java
@Configuration
public class SecurityConfig {
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12); // 12 rounds, ~250ms
    }
}

// 废弃 utils/PasswordEncoder.java，UserServiceImpl 改用注入的 PasswordEncoder
```

**涉及文件：**
- 新建 `config/SecurityConfig.java`
- 修改 `service/impl/UserServiceImpl.java`（注册/登录逻辑）
- 标记 `utils/PasswordEncoder.java` 为 `@Deprecated`

---

### 1.2 接口参数校验

**现状：** Controller 层无 `@Validated` 注解，Entity 无 JSR-303 约束。非法参数直接穿透到 Service 层。

**目标：** Controller 入口校验 + Entity 字段约束 + 统一校验异常处理。

**具体改动：**

```java
// Entity 增加约束
@Data
public class User {
    @NotBlank(message = "手机号不能为空")
    @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
    private String phone;

    @Size(min = 2, max = 20, message = "昵称长度2-20字符")
    private String nickName;
}

// Controller 增加校验
@PostMapping("/code")
public Result sendCode(@RequestParam @NotBlank String phone, 
                       @RequestParam(defaultValue = "login") String type) { ... }

// WebExceptionAdvice 增加校验异常处理
@ExceptionHandler(MethodArgumentNotValidException.class)
public Result handleValidation(MethodArgumentNotValidException e) {
    String msg = e.getBindingResult().getFieldErrors().stream()
        .map(FieldError::getDefaultMessage).collect(Collectors.joining(", "));
    return Result.fail(msg);
}
```

**涉及文件：**
- 修改所有 `entity/*.java`（共 12 个，增加字段约束）
- 修改所有 `controller/*.java`（共 12 个，增加 `@Validated`）
- 修改 `config/WebExceptionAdvice.java`（增加校验异常处理）
- pom.xml 增加 `spring-boot-starter-validation`（可能已由 web starter 传递）

---

### 1.3 XSS 过滤 & SQL 注入防护

**现状：** 无输入清洗。搜索接口 `ShopController.search` 直接拼接 keyword。

**目标：** 全局 XSS Filter + 参数白名单 + MyBatis 参数化查询审查。

**具体改动：**

```java
// 新建 XssFilter.java
@Component
@WebFilter(urlPatterns = "/*")
public class XssFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, 
                         FilterChain chain) throws IOException, ServletException {
        chain.doFilter(new XssRequestWrapper((HttpServletRequest) request), response);
    }
}

// XssRequestWrapper 对 getParameter/getParameterValues 做 HTML 转义
// 同时检查现有 MyBatis Mapper XML 是否使用了 ${}（应全部改为 #{}）
```

**涉及文件：**
- 新建 `config/XssFilter.java`
- 新建 `config/XssRequestWrapper.java`
- 审查 `resources/mapper/*.xml`（2 个文件，确认无 `${}` 注入点）
- `MvcConfig.java` 增加 Filter 注册

---

### 1.4 敏感信息脱敏

**现状：** 日志中可打印完整手机号（`UserServiceImpl.login` 有 `log.debug`）。

**目标：** 手机号中间 4 位脱敏（138****1234）+ 日志脱敏配置。

**具体改动：**

```java
// 新建 SensitiveDataUtils.java
public class SensitiveDataUtils {
    public static String maskPhone(String phone) {
        if (phone == null || phone.length() != 11) return phone;
        return phone.substring(0, 3) + "****" + phone.substring(7);
    }
}

// logback-spring.xml 增加脱敏规则
// %replace(%msg){'(1[3-9]\d{2})\d{4}(\d{4})', '$1****$2'}
```

**涉及文件：**
- 新建 `utils/SensitiveDataUtils.java`
- 新建 `src/main/resources/logback-spring.xml`
- 修改所有 debug 日志中的手机号打印

---

### 1.5 接口限流加固

**现状：** 已有 `@RateLimit` AOP + Lua 滑动窗口/令牌桶。但缺少针对 IP 的全局防盗刷策略。

**目标：** 增加 IP 级别全局限流（如单 IP 每秒最多 100 请求），结合现有的接口级别限流。

**具体改动：**

```java
// 新建 GlobalRateLimitInterceptor.java
@Component
public class GlobalRateLimitInterceptor implements HandlerInterceptor {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    
    @Override
    public boolean preHandle(HttpServletRequest request, 
                             HttpServletResponse response, Object handler) {
        String ip = getClientIp(request);
        String key = "rate_limit:ip:" + ip;
        Long count = stringRedisTemplate.opsForValue().increment(key);
        if (count == 1) stringRedisTemplate.expire(key, 1, TimeUnit.SECONDS);
        if (count != null && count > 100) {
            response.setStatus(429);
            response.getWriter().write("{\"success\":false,\"errorMsg\":\"请求过于频繁\"}");
            return false;
        }
        return true;
    }
}
```

**涉及文件：**
- 新建 `interceptor/GlobalRateLimitInterceptor.java`
- 修改 `config/MvcConfig.java`（注册拦截器）

---

## 二、可靠性保障体系

### 2.1 统一异常处理 & 错误码体系

**现状：** `WebExceptionAdvice` 仅捕获 `RuntimeException`，返回 "服务器异常"。Service 层有时抛异常、有时返回 `Result.fail()`，不一致。无错误码枚举。

**目标：** 分层错误码枚举 + 业务异常类 + 统一异常处理返回标准结构。

**具体改动：**

```java
// 新建 exception/ErrorCode.java
public enum ErrorCode {
    // 用户 1xxxx
    USER_NOT_FOUND(10001, "用户不存在"),
    USER_PHONE_EXIST(10002, "手机号已注册"),
    VERIFY_CODE_ERROR(10003, "验证码错误"),
    // 商铺 2xxxx
    SHOP_NOT_FOUND(20001, "商铺不存在"),
    // 秒杀 3xxxx
    SECKILL_STOCK_EMPTY(30001, "库存不足"),
    SECKILL_DUPLICATE(30002, "禁止重复下单"),
    // 系统 9xxxx
    SYSTEM_ERROR(90001, "系统繁忙，请稍后重试"),
    RATE_LIMIT(90002, "请求过于频繁");
    
    private final int code;
    private final String message;
}

// 新建 exception/BizException.java
public class BizException extends RuntimeException {
    private final ErrorCode errorCode;
    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}

// 改造 WebExceptionAdvice.java
@ExceptionHandler(BizException.class)
public Result handleBizException(BizException e) {
    return Result.fail(e.getErrorCode().getCode(), e.getMessage());
}

@ExceptionHandler(Exception.class)
public Result handleException(Exception e) {
    log.error("Unhandled exception", e);
    return Result.fail(ErrorCode.SYSTEM_ERROR.getCode(), ErrorCode.SYSTEM_ERROR.getMessage());
}
```

**设计原则：**
- Service 层只抛 `BizException`，不返回 `Result`
- Controller 层统一返回 `Result`，通过 try-catch 或 AOP 处理
- 错误码 5 位：1 位模块 + 4 位具体错误

**涉及文件：**
- 新建 `exception/ErrorCode.java`
- 新建 `exception/BizException.java`
- 改造 `config/WebExceptionAdvice.java`
- 改造所有 `service/impl/*.java`（8 个 Service，统一抛异常方式）

---

### 2.2 分布式锁统一

**现状：** 同时存在 `SimpleRedisLock`（自研，无 WatchDog）和 Redisson 锁。`SimpleRedisLock` 存在：锁超时后业务未执行完 → 锁自动释放 → 其他线程获取锁 → 并发问题。

**目标：** 删除自研锁，统一使用 Redisson（自带 WatchDog 自动续期 + 可重入 + 红锁）。

**具体改动：**

```java
// 所有使用 SimpleRedisLock 的地方改为：
RLock lock = redissonClient.getLock("lock:order:" + userId);
try {
    boolean acquired = lock.tryLock(10, 30, TimeUnit.SECONDS); // 等10s, 租约30s
    if (!acquired) throw new BizException(ErrorCode.LOCK_FAILED);
    // 业务逻辑
} finally {
    if (lock.isHeldByCurrentThread()) lock.unlock();
}
```

**涉及文件：**
- 删除 `utils/SimpleRedisLock.java`
- 删除 `utils/ILock.java`
- 审查并改造所有使用 `SimpleRedisLock` 的 Service
- `VoucherOrderServiceImpl.java` 已经使用 Redisson（保持不变）
- `VoucherOrderKafkaServiceImpl.java` 已经使用 Redisson（保持不变）

---

### 2.3 分布式 ID 时钟回拨保护

**现状：** `RedisIdWorker` 基于"时间戳（32位）+ Redis 自增（32位）"生成 64 位 ID。如果服务器时钟回拨（NTP 校时），可能产生重复 ID。

**目标：** 增加时钟回拨检测，回拨时拒绝生成 ID 或等待时钟追上。

**具体改动：**

```java
// RedisIdWorker.java 增加回拨检测
@Component
public class RedisIdWorker {
    private volatile long lastTimestamp = -1L;
    
    public synchronized long nextId(String keyPrefix) {
        long current = System.currentTimeMillis() / 1000;
        if (current < lastTimestamp) {
            long back = lastTimestamp - current;
            if (back > 3) {  // 回拨超过 3 秒，直接拒绝
                throw new BizException(ErrorCode.CLOCK_BACKWARD);
            }
            // 回拨 ≤ 3 秒，sleep 等待时钟追上
            Thread.sleep(back * 1000 + 100);
            current = System.currentTimeMillis() / 1000;
        }
        lastTimestamp = current;
        // ... 原有逻辑
    }
}
```

**涉及文件：**
- 改造 `utils/RedisIdWorker.java`

---

### 2.4 Kafka 副本数 & 高可用

**现状：** replication-factor=1, min-insync-replicas=1。单点故障即丢消息。

**目标：** 生产环境 3 副本 + minISR=2 + unclean.leader.election.enable=false。

**具体改动：**

```yaml
# application-prod.yaml（新建）
app:
  kafka:
    topic:
      replication-factor: 3
      min-insync-replicas: 2

spring:
  kafka:
    producer:
      acks: all
      properties:
        enable.idempotence: true
        max.in.flight.requests.per.connection: 5
    consumer:
      enable-auto-commit: false
      auto-offset-reset: latest  # 生产改 latest，避免重启重放全部历史
```

**涉及文件：**
- 新建 `src/main/resources/application-prod.yaml`
- 修改 `config/KafkaTopicConfig.java`（注入 `${app.kafka.topic.min-insync-replicas}` 到 TopicBuilder）

---

### 2.5 Canal 高可用 & 降级

**现状：** 单点 Canal，挂掉后缓存淘汰停止。TTL 是唯一兜底。

**目标：** Canal 异常时自动降级到"业务代码手动淘汰"模式 + 监控告警。

**具体改动：**

```java
// CanalEvictListener.java 增加健康检查 + 降级
@Component
public class CanalEvictListener {
    private volatile boolean canalHealthy = true;
    
    @Scheduled(fixedDelay = 30000)
    public void healthCheck() {
        // 检测 Canal 连接状态
        // canalHealthy = checkConnection();
        metrics.setCanalHealth(canalHealthy);
    }
    
    // 对外暴露降级开关
    public boolean isHealthy() { return canalHealthy; }
}

// CacheFacade 降级逻辑
public void evict(String key) {
    try {
        cacheAside.evict(key);
        pubSub.publish(key);
    } catch (Exception e) {
        // 直接删本地 + Redis，不广播
        cacheAside.evict(key);
        log.warn("Cache evict fallback, pub/sub failed", e);
    }
}
```

**涉及文件：**
- 改造 `cache/sync/CanalEvictListener.java`
- 改造 `cache/CacheFacade.java`（增加降级逻辑）
- 新建 `application-prod.yaml` Canal 集群配置

---

### 2.6 数据库连接池加固

**现状：** 使用 Spring Boot 默认 HikariCP，但无显式配置。

**目标：** 显式配置连接池参数，防止慢查询耗尽连接。

```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 20
      minimum-idle: 5
      idle-timeout: 300000
      connection-timeout: 5000
      max-lifetime: 1200000
      validation-timeout: 3000
      leak-detection-threshold: 10000  # 10s 未归还 → 日志告警
```

---

## 三、可观测性体系

### 3.1 分布式链路追踪

**现状：** 无 traceId。同一个请求经过 Controller → Service → Mapper → Redis → Kafka，出问题时无法串联日志。

**目标：** 集成 SkyWalking 或 Micrometer Tracing（Spring Boot 3），至少实现 traceId 在日志中输出。

**具体改动（方案 A：轻量级手动 traceId）：**

```java
// 新建 filter/TraceIdFilter.java
@WebFilter(urlPatterns = "/*")
public class TraceIdFilter implements Filter {
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, 
                         FilterChain chain) throws IOException, ServletException {
        String traceId = Optional.ofNullable(((HttpServletRequest) request).getHeader("X-Trace-Id"))
            .orElse(UUID.randomUUID().toString().replace("-", ""));
        MDC.put("traceId", traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.clear();
        }
    }
}

// logback-spring.xml pattern 增加 %X{traceId}
// [%d{yyyy-MM-dd HH:mm:ss.SSS}] [%thread] [%X{traceId}] %-5level %logger - %msg%n
```

**具体改动（方案 B：SkyWalking Agent）：**

```bash
# 启动脚本增加 SkyWalking agent
java -javaagent:/path/to/skywalking-agent.jar \
     -Dskywalking.agent.service_name=hmdp \
     -Dskywalking.collector.backend_service=127.0.0.1:11800 \
     -jar hmdp.jar
```

**涉及文件：**
- 新建 `filter/TraceIdFilter.java`
- 新建 `src/main/resources/logback-spring.xml`
- pom.xml 可选增加 `micrometer-tracing-bridge-brave`（Spring Boot 3）

---

### 3.2 结构化日志

**现状：** 默认 Spring Boot 文本格式日志，无法被 ELK/Loki 高效检索。

**目标：** JSON 格式日志输出到文件，Console 保留文本格式。

```xml
<!-- logback-spring.xml -->
<appender name="JSON_FILE" class="ch.qos.logback.core.rolling.RollingFileAppender">
    <file>logs/hmdp.json</file>
    <encoder class="net.logstash.logback.encoder.LogstashEncoder"/>
    <rollingPolicy class="ch.qos.logback.core.rolling.TimeBasedRollingPolicy">
        <fileNamePattern>logs/hmdp.%d{yyyy-MM-dd}.json.gz</fileNamePattern>
        <maxHistory>30</maxHistory>
    </rollingPolicy>
</appender>
```

**涉及文件：**
- pom.xml 增加 `logstash-logback-encoder`
- 新建 `src/main/resources/logback-spring.xml`

---

### 3.3 Grafana Dashboard 模板 & 告警规则

**现状：** 有 Micrometer 指标 + `/actuator/prometheus` 端点，但无 Dashboard 和告警规则。

**目标：** 提供 Grafana Dashboard JSON 模板 + Prometheus 告警规则文件。

**具体改动：**

创建以下告警规则（Prometheus Rule）：

```yaml
# prometheus-alerts.yml（新建）
groups:
  - name: hmdp
    rules:
      - alert: CacheL1HitRateLow
        expr: rate(cache_hit_total{tier="l1",result="hit"}[5m]) / rate(cache_hit_total{tier="l1"}[5m]) < 0.8
        for: 5m
        annotations:
          summary: "L1 cache hit rate < 80%"
          
      - alert: CacheRebuildFailure
        expr: increase(cache_logical_rebuild_total{result="failure"}[5m]) > 0
        annotations:
          summary: "Logical expirerebuild failure detected"
          
      - alert: KafkaDlqMessage
        expr: increase(app_kafka_dlq_messages_total[5m]) > 0
        annotations:
          summary: "Kafka DLQ received messages, check immediately"
          
      - alert: DbSlowQuery
        expr: histogram_quantile(0.99, rate(cache_get_duration_seconds_bucket{tier="db"}[5m])) > 0.05
        for: 5m
        annotations:
          summary: "DB p99 query time > 50ms"
```

**涉及文件：**
- 新建 `docs/grafana-dashboard.json`
- 新建 `docs/prometheus-alerts.yml`

---

### 3.4 健康检查 & 就绪探针

**现状：** 有 Actuator 但无自定义健康检查。

**目标：** 增加 Redis/Kafka/MySQL/Canal 连通性检查。

```java
// 新建 health/RedisHealthIndicator.java
@Component
public class RedisHealthIndicator implements HealthIndicator {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    
    @Override
    public Health health() {
        try {
            stringRedisTemplate.opsForValue().get("health:check");
            return Health.up().build();
        } catch (Exception e) {
            return Health.down().withDetail("error", e.getMessage()).build();
        }
    }
}
```

**涉及文件：**
- 新建 `health/RedisHealthIndicator.java`
- 新建 `health/KafkaHealthIndicator.java`
- 新建 `health/CanalHealthIndicator.java`

---

## 四、数据与存储体系

### 4.1 数据库版本管理（Flyway）

**现状：** SQL 文件分散在 `resources/sql/`，靠手工执行。无法追踪哪些 SQL 已执行过。

**目标：** Flyway 自动迁移，所有 DDL 纳入版本管理。

**具体改动：**

```
src/main/resources/db/migration/
├── V1__init_schema.sql          # 现有所有建表语句合并
├── V2__kafka_outbox.sql         # tb_kafka_outbox
├── V3__subscribe_voucher.sql    # tb_subscribe_voucher
├── V4__add_order_unique_index.sql
└── V5__add_outbox_version_column.sql
```

```xml
<!-- pom.xml -->
<dependency>
    <groupId>org.flywaydb</groupId>
    <artifactId>flyway-core</artifactId>
</dependency>
```

**涉及文件：**
- pom.xml 增加 flyway 依赖
- 新建 `resources/db/migration/` 目录，整理 SQL 文件
- 删除 `resources/sql/` 目录（或保留作为参考）

---

### 4.2 敏感配置外置

**现状：** 数据库密码、飞书 Webhook 等明文写在 `application.yaml`。

**目标：** 敏感配置使用环境变量或配置中心。

```yaml
# application.yaml 改为占位符
spring:
  datasource:
    password: ${DB_PASSWORD:1}          # 默认值仅开发环境
  redis:
    password: ${REDIS_PASSWORD:}

app:
  kafka:
    alert:
      feishu-webhook: ${FEISHU_WEBHOOK:}
```

```bash
# 生产环境通过环境变量注入
export DB_PASSWORD=prod_secret
export FEISHU_WEBHOOK=https://open.feishu.cn/...
```

---

### 4.3 Redis 缓存 Key 命名规范 & 统一管理

**现状：** Key 分散在各 Service 的字符串常量中，命名不统一（有的 `cache:shop:`，有的 `seckill:stock:`）。

**目标：** 统一到 `RedisConstants`，分为 cache / lock / data / stream 四类。

```java
// RedisConstants.java 扩展
public class RedisConstants {
    // CACHE — 缓存数据
    public static final String CACHE_SHOP = "cache:shop:";
    public static final String CACHE_SHOP_TYPE = "cache:type";
    public static final String CACHE_BLOG = "cache:blog:";
    public static final String CACHE_USER = "cache:user:";
    
    // LOCK — 分布式锁
    public static final String LOCK_ORDER = "lock:order:";
    public static final String LOCK_CACHE_REBUILD = "lock:cache:rebuild:";
    
    // DATA — 业务数据（非缓存）
    public static final String SECKILL_STOCK = "seckill:stock:";
    public static final String SECKILL_ORDER = "seckill:order:";
    public static final String BLOG_LIKED = "blog:liked:";
    public static final String FEED = "feed:";
    
    // STREAM — 消息队列
    public static final String STREAM_ORDERS = "stream.orders";
    
    // KAFKA_IDEMPOTENT — 消费幂等
    public static final String KAFKA_CONSUMED = "kafka:consumed:";
}
```

**涉及文件：**
- 改造 `utils/RedisConstants.java`
- 全局替换分散在各 Service 中的 Redis Key 字符串

---

### 4.4 MySQL 索引优化

**现状：** 部分查询可能存在全表扫描风险（如 `VoucherOrder` 按 userId + voucherId 查询）。

**目标：** 审查所有查询条件，建立合适的索引。

```sql
-- 高风险查询 → 索引覆盖
-- ShopServiceImpl: queryById (主键，已有索引)
-- BlogServiceImpl: queryHotBlog (ORDER BY liked DESC，需 liked 索引)
-- VoucherOrderServiceImpl: eq(VoucherOrder::getVoucherId).eq(VoucherOrder::getUserId)
--   → 需要联合唯一索引 idx_voucher_user (voucher_id, user_id)

ALTER TABLE tb_voucher_order ADD UNIQUE INDEX idx_voucher_user (voucher_id, user_id);
ALTER TABLE tb_blog ADD INDEX idx_liked (liked DESC);
ALTER TABLE tb_follow ADD INDEX idx_follow_user (follow_user_id);
ALTER TABLE tb_follow ADD INDEX idx_user_id (user_id);
```

**涉及文件：**
- 新建 SQL 迁移文件（Flyway 版本）

---

## 五、测试与质量保障体系

### 5.1 单元测试补全

**现状：** 13 个测试文件，但只有 4 个是业务测试（KafkaIdempotent、VoucherService、VoucherOrder、SeckillVoucher），其余为 Demo 类。核心 Service 几乎无测试。

**目标：** P0 模块覆盖率 ≥ 70%。

**优先级：**

| 优先级 | 测试目标 | 原因 |
|--------|---------|------|
| P0 | `ShopServiceImpl` CRUD + 缓存策略 | 核心业务流程 |
| P0 | `VoucherOrderServiceImpl.seckillVoucher` | 秒杀核心，错一个 = 资损 |
| P0 | `CacheFacade` 四大策略 | 缓存基础设施，所有业务依赖 |
| P1 | `BlogServiceImpl` CRUD + 点赞 | 内容核心 |
| P1 | `UserServiceImpl` 登录/注册 | 入口业务 |
| P1 | `OutboxEventPublisher` + `OutboxDispatcher` | 消息可靠性 |
| P2 | Controller 层 HTTP 集成测试 | E2E 验证 |

**示例（ShopServiceImpl 测试）：**

```java
@SpringBootTest
@Transactional  // 测试结束自动回滚
class ShopServiceImplTest {
    @MockBean
    private CacheFacade cacheFacade;
    @Resource
    private IShopService shopService;
    
    @Test
    void queryById_cacheHit_returnsShop() {
        Shop shop = new Shop().setId(1L).setName("测试商铺");
        when(cacheFacade.get(eq("cache:shop:"), eq(1L), eq(Shop.class), any(), any()))
            .thenReturn(shop);
        
        Result result = shopService.queryById(1L);
        
        assertTrue(result.getSuccess());
        assertEquals("测试商铺", ((Shop) result.getData()).getName());
    }
    
    @Test
    void update_usesDoubleDelete() {
        Shop shop = new Shop().setId(1L).setName("新名称");
        
        shopService.update(shop);
        
        verify(cacheFacade).doubleDelete(eq("cache:shop:1"), any(), eq(200L));
    }
}
```

**涉及文件（预计新增）：**
- `service/impl/ShopServiceImplTest.java`
- `service/impl/VoucherOrderServiceImplTest.java`（补充秒杀逻辑）
- `service/impl/BlogServiceImplTest.java`
- `service/impl/UserServiceImplTest.java`
- `cache/CacheFacadeTest.java`
- `utils/kafka/OutboxEventPublisherTest.java`

---

### 5.2 集成测试 & E2E

**现状：** 无 HTTP 层测试，Controller 未经验证。

**目标：** 至少核心链路（秒杀、登录、商铺查询）有 E2E 测试。

```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class VoucherOrderE2ETest {
    @Resource
    private MockMvc mockMvc;
    
    @Test
    void seckillVoucher_fullFlow() throws Exception {
        // 1. 登录获取 token
        MvcResult loginResult = mockMvc.perform(post("/user/login")
                .param("phone", "13800138000")
                .param("code", "123456"))
            .andExpect(status().isOk())
            .andReturn();
        // 2. 秒杀
        // 3. 验证订单创建
    }
}
```

**涉及文件（预计新增）：**
- `controller/ShopControllerE2ETest.java`
- `controller/VoucherOrderControllerE2ETest.java`

---

### 5.3 压力测试方案

**现状：** 有 `ConcurrencyLoadTest`（Demo 级别），非正式压测。

**目标：** 提供 JMeter 脚本或 wrk 脚本 + 压测报告模板。

```bash
# wrk 秒杀压测脚本
wrk -t4 -c100 -d30s \
    -H "authorization: <token>" \
    -s seckill.lua \
    http://localhost:8081/voucher-order/seckill/1
```

**涉及文件：**
- 新建 `stress-test/seckill.jmx`（JMeter）
- 新建 `stress-test/seckill.lua`（wrk）
- 新建 `docs/load-test-plan.md`（压测计划）

---

### 5.4 JaCoCo 覆盖率门槛

```xml
<!-- pom.xml -->
<plugin>
    <groupId>org.jacoco</groupId>
    <artifactId>jacoco-maven-plugin</artifactId>
    <executions>
        <execution>
            <goals><goal>prepare-agent</goal></goals>
        </execution>
        <execution>
            <id>report</id>
            <phase>test</phase>
            <goals><goal>report</goal></goals>
        </execution>
        <execution>
            <id>check</id>
            <goals><goal>check</goal></goals>
            <configuration>
                <rules>
                    <rule>
                        <element>BUNDLE</element>
                        <limits>
                            <limit><counter>LINE</counter><value>COVEREDRATIO</value><minimum>0.70</minimum></limit>
                        </limits>
                    </rule>
                </rules>
            </configuration>
        </execution>
    </executions>
</plugin>
```

---

## 六、CI/CD 与容器化体系

### 6.1 Dockerfile

**现状：** 无容器化配置。

**目标：** 多阶段构建，分离构建和运行镜像。

```dockerfile
# Dockerfile（新建）
FROM maven:3.8-openjdk-8 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn dependency:go-offline
COPY src ./src
RUN mvn package -DskipTests -o

FROM openjdk:8-jre-alpine
RUN apk add --no-cache curl
COPY --from=build /app/target/hmdp-*.jar /app/hmdp.jar
EXPOSE 8081
HEALTHCHECK --interval=30s --timeout=3s --retries=3 \
    CMD curl -f http://localhost:8081/actuator/health || exit 1
ENTRYPOINT ["java", "-Xms512m", "-Xmx1g", "-XX:+HeapDumpOnOutOfMemoryError", "-jar", "/app/hmdp.jar"]
```

### 6.2 docker-compose 本地开发环境

```yaml
# docker-compose.yml（新建）
version: '3.8'
services:
  mysql:
    image: mysql:8.0
    environment:
      MYSQL_ROOT_PASSWORD: 1
      MYSQL_DATABASE: hmdp
    ports: ["3306:3306"]
    volumes: ["./data/mysql:/var/lib/mysql"]
    
  redis:
    image: redis:7-alpine
    ports: ["6379:6379"]
    
  kafka:
    image: bitnami/kafka:3.5
    environment:
      KAFKA_CFG_ZOOKEEPER_CONNECT: zookeeper:2181
    depends_on: [zookeeper]
    ports: ["9092:9092"]
    
  zookeeper:
    image: bitnami/zookeeper:3.8
    ports: ["2181:2181"]
```

**涉及文件：**
- 新建 `Dockerfile`
- 新建 `docker-compose.yml`
- 新建 `.dockerignore`

---

### 6.3 CI Pipeline（GitHub Actions）

```yaml
# .github/workflows/ci.yml（新建）
name: CI
on: [push, pull_request]
jobs:
  build:
    runs-on: ubuntu-latest
    services:
      mysql:
        image: mysql:8.0
        env:
          MYSQL_ROOT_PASSWORD: 1
          MYSQL_DATABASE: hmdp
        ports: ["3306:3306"]
      redis:
        image: redis:7-alpine
        ports: ["6379:6379"]
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          java-version: '8'
          distribution: 'temurin'
      - name: Build & Test
        run: mvn verify jacoco:report
      - name: Upload Coverage
        uses: codecov/codecov-action@v4
```

**涉及文件：**
- 新建 `.github/workflows/ci.yml`

---

### 6.4 多环境配置拆分

**现状：** 仅 `application.yaml`，dev/prod 混在一起。

**目标：** dev / test / prod 三套 profile。

```
resources/
├── application.yaml              # 公共配置
├── application-dev.yaml          # 本地开发
├── application-test.yaml         # CI 环境
└── application-prod.yaml         # 生产环境
```

---

## 七、代码架构与规范

### 7.1 Swagger / Knife4j API 文档

**现状：** 无 API 文档。12 个 Controller 的接口定义不透明。

**目标：** Knife4j 自动生成 + 在线调试。

```xml
<!-- pom.xml -->
<dependency>
    <groupId>com.github.xiaoymin</groupId>
    <artifactId>knife4j-openapi2-spring-boot-starter</artifactId>
    <version>4.3.0</version>
</dependency>
```

```java
// 每个 Controller 增加注解
@Api(tags = "秒杀订单")
@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {
    
    @ApiOperation("秒杀优惠券（Redis Stream 路径）")
    @ApiImplicitParam(name = "id", value = "优惠券ID", required = true)
    @PostMapping("/seckill/{id}")
    public Result seckillVoucher(@PathVariable Long id) { ... }
}
```

**涉及文件：**
- pom.xml 增加 Knife4j 依赖
- 修改所有 Controller（增加注解，共 12 个）
- `config/MvcConfig.java` 放行 `/doc.html` 路径

---

### 7.2 清理废弃代码 & TODO

**现状：** 大量注释掉的旧代码（`VoucherOrderServiceImpl` 中有两个整段被注释的 `seckillVoucher` 方法），未完成的 `logout` 接口。

**目标：** 清理或标记 `@Deprecated`。

**具体改动：**

```java
// VoucherOrderServiceImpl.java：删除两个注释掉的 seckillVoucher 方法（约 80 行）
// UserController.java：实现 logout 或明确标记 TODO
// BlogServiceImpl.java：删除注释掉的旧代码
```

**涉及文件：**
- `controller/UserController.java`（logout 实现或标记）
- `service/impl/VoucherOrderServiceImpl.java`（删除注释代码）
- `service/impl/BlogServiceImpl.java`（清理注释代码）
- 全局搜索 `//    ` 开头的注释代码块

---

### 7.3 Service 层不直接返回 Result

**现状：** 部分 Service 方法返回 `Result` 对象（Web 层概念泄漏到业务层）。

**目标：** Service 层返回业务对象或抛 BizException，Controller 层统一封装 `Result`。

**改造前：**
```java
// ShopServiceImpl
public Result queryById(Long id) {
    if (id == null) return Result.fail("id不能为空");
    Shop shop = getById(id);
    if (shop == null) return Result.fail("商铺不存在");
    return Result.ok(shop);
}
```

**改造后：**
```java
// ShopServiceImpl
public Shop queryById(Long id) {
    if (id == null) throw new BizException(ErrorCode.PARAM_ERROR);
    Shop shop = getById(id);
    if (shop == null) throw new BizException(ErrorCode.SHOP_NOT_FOUND);
    return shop;
}

// ShopController
@GetMapping("/{id}")
public Result queryById(@PathVariable Long id) {
    return Result.ok(shopService.queryById(id));
}
```

**涉及文件：**
- 所有 `service/impl/*.java`（8 个 Service）
- 所有 `controller/*.java`（12 个 Controller，对应调整）

---

### 7.4 配置中心接入（Nacos）

**现状：** 所有配置在本地 yaml 中，修改需重启。

**目标：** 热配置（如限流阈值、缓存 TTL、Kafka 分区数）迁移到 Nacos。

```yaml
# application.yaml
spring:
  cloud:
    nacos:
      config:
        server-addr: 127.0.0.1:8848
        file-extension: yaml
```

```java
// 动态配置示例：缓存 TTL 可热更新
@RefreshScope
@Component
public class CacheOptionsProvider {
    @Value("${cache.redis.ttl:600}")
    private long defaultRedisTtl;
}
```

**涉及文件：**
- pom.xml 增加 `spring-cloud-starter-alibaba-nacos-config`
- 新建 `bootstrap.yaml`
- `config/` 下相关类增加 `@RefreshScope`

---

## 八、前端工程化

### 8.1 前端错误处理 & 全局拦截

**现状：** Axios interceptor 有 token 刷新逻辑，但缺少统一的错误提示和网络异常处理。

**具体改动：**

```typescript
// api/client.ts 增强
client.interceptors.response.use(
  (response) => response,
  (error) => {
    if (!error.response) {
      Toast.show({ icon: 'fail', content: '网络连接失败，请检查网络' });
      return Promise.reject(error);
    }
    const { status, data } = error.response;
    switch (status) {
      case 401:
        useAuthStore.getState().logout();
        window.location.href = '/login';
        break;
      case 403:
        Toast.show({ icon: 'fail', content: '无权限访问' });
        break;
      case 429:
        Toast.show({ icon: 'fail', content: '请求过于频繁，请稍后再试' });
        break;
      case 500:
        Toast.show({ icon: 'fail', content: data?.errorMsg || '服务器异常' });
        break;
    }
    return Promise.reject(error);
  }
);
```

---

### 8.2 前端加载态 & 空状态

**现状：** 部分页面有 `EmptyState` 组件，但加载骨架屏（Skeleton）不统一。

**具体改动：**

```typescript
// 统一封装的 DataView 组件
function DataView({ loading, error, empty, data, children }) {
  if (loading) return <Skeleton />;
  if (error) return <ErrorBlock onRetry={refetch} />;
  if (empty) return <EmptyState />;
  return children(data);
}
```

---

### 8.3 前端环境变量

```bash
# .env.development
VITE_API_BASE_URL=http://localhost:8081

# .env.production
VITE_API_BASE_URL=https://api.surlives.com
```

---

## 九、文档与 API 管理

### 9.1 补充缺失的业务模块文档

| 文档 | 内容 | 优先级 |
|------|------|--------|
| `docs/api-reference.md` | 所有接口的请求/响应示例 | P0 |
| `docs/deployment-guide.md` | 部署步骤（含 Docker/K8s） | P1 |
| `docs/architecture-decision-records.md` | 关键架构决策记录（ADR） | P1 |
| `docs/oncall-runbook.md` | On-Call 应急手册 | P2 |

---

### 9.2 项目 README 完善

**现状：** README 已修改但可能不完整。

**目标：** 包含：项目简介、技术栈、快速启动、接口文档链接、架构图。

---

## 十、实施优先级与路线图

### Phase 1 — 安全兜底（1-2 周）

```
□ 1.1 BCrypt 密码加密
□ 1.2 参数校验 JSR-303
□ 1.5 全局 IP 限流
□ 7.2 清理废弃代码
```

### Phase 2 — 可观测性（1 周）

```
□ 3.1 traceId + MDC
□ 3.2 结构化日志
□ 3.4 健康检查
□ 9.1 API 文档 Knife4j
```

### Phase 3 — 可靠性加固（2 周）

```
□ 2.1 统一异常处理 + 错误码
□ 2.2 删除自研分布式锁
□ 2.3 时钟回拨保护
□ 2.6 连接池参数显式配置
```

### Phase 4 — 测试体系（2 周）

```
□ 5.1 P0 单元测试（Shop、VoucherOrder、CacheFacade）
□ 5.1 P1 单元测试（Blog、User、Outbox）
□ 5.2 E2E 核心链路测试
□ 5.4 JaCoCo 覆盖率门槛
```

### Phase 5 — DevOps（1 周）

```
□ 6.1 Dockerfile
□ 6.2 docker-compose
□ 6.3 CI Pipeline
□ 6.4 多环境配置拆分
```

### Phase 6 — 数据与架构优化（2 周）

```
□ 4.1 Flyway 数据库版本管理
□ 4.3 Redis Key 规范统一
□ 4.4 索引优化
□ 7.3 Service 层去 Result
□ 4.2 敏感配置外置
```

### Phase 7 — 高级特性（按需）

```
□ 2.4 Kafka 副本数（生产前）
□ 2.5 Canal HA（生产前）
□ 3.3 Grafana Dashboard
□ 5.3 压力测试
□ 7.4 Nacos 配置中心
```

---

## 附录：改造前后对比总览

| 维度 | 改造前 | 改造后 |
|------|--------|--------|
| **密码安全** | MD5+Salt | BCrypt(12 rounds) |
| **异常处理** | 全部返回 "服务器异常" | 5位错误码 + BizException |
| **分布式锁** | 自研锁（无续期） + Redisson 混用 | 统一 Redisson |
| **日志** | 文本格式，无 traceId | JSON + traceId |
| **测试** | 4 个业务测试 | P0 覆盖率 ≥ 70% |
| **部署** | 手工启动 jar | Docker + docker-compose + CI |
| **API 文档** | 无 | Knife4j 在线文档 |
| **数据库变更** | 手工执行 SQL | Flyway 自动迁移 |
| **配置管理** | 单文件明文 | 多环境 + 敏感信息外置 |
| **Kafka** | replication-factor=1 | replication-factor=3, minISR=2 |
| **前端** | 可用但体验待优化 | 骨架屏 + 统一错误处理 + 环境变量 |

---

> 本报告覆盖 7 大体系、40+ 具体改造项。每个改造项均可独立实施，建议按 Phase 1→7 的优先级推进。
> 
> 实际落地时，请根据团队人力和上线时间线调整范围。核心原则：**先兜底（安全+监控），再加固（可靠性），最后优化（架构+体验）。**
