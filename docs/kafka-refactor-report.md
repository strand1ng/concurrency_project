# Kafka 重构报告

## 1. 目标

本次重构把项目内原有“业务代码直接发 Kafka + 消费端局部重试”的实现，调整为以下结构：

- 生产端：Outbox Pattern
- 服务端：Topic 参数模板化，支持副本/分区/`min.insync.replicas`
- 消费端：手动提交 Offset + Redis 业务幂等 + MySQL 唯一索引
- 重试端：自定义 10s / 30s / 1m 延迟重试 Topic
- 兜底端：统一 DLQ Topic + Prometheus 指标 + 飞书告警

## 2. 本次代码改动

### 2.1 生产端

- 新增 Outbox 实体/Mapper/Service：
  - `src/main/java/com/hmdp/entity/KafkaOutboxMessage.java`
  - `src/main/java/com/hmdp/mapper/KafkaOutboxMessageMapper.java`
  - `src/main/java/com/hmdp/service/IKafkaOutboxService.java`
  - `src/main/java/com/hmdp/service/impl/KafkaOutboxServiceImpl.java`
- Outbox 表新增 `version` 字段，配套接入 MyBatis-Plus 乐观锁：
  - `src/main/java/com/hmdp/entity/KafkaOutboxMessage.java`
  - `src/main/java/com/hmdp/config/MybatisConfig.java`
- 新增 Outbox 发布器与调度器：
  - `src/main/java/com/hmdp/utils/kafka/OutboxEventPublisher.java`
  - `src/main/java/com/hmdp/utils/kafka/OutboxDispatcher.java`
  - `src/main/java/com/hmdp/utils/kafka/OutboxRetryScheduler.java`
- 生产端业务不再直发 Kafka，统一改为写 Outbox：
  - 秒杀下单：`src/main/java/com/hmdp/service/impl/VoucherOrderKafkaServiceImpl.java`
  - 库存回流：`src/main/java/com/hmdp/service/impl/VoucherServiceImpl.java`
  - 优惠券通知：`src/main/java/com/hmdp/service/impl/VoucherServiceImpl.java`

### 2.2 严格参数与 Topic 模板

- Producer 参数收敛到 `acks=all`、`enable.idempotence=true`、`max.in.flight.requests.per.connection=5`
- 新增 Topic 配置类：
  - `src/main/java/com/hmdp/config/KafkaTopicConfig.java`
- 新增 Topic 常量：
  - `src/main/java/com/hmdp/utils/kafka/KafkaTopics.java`

### 2.3 消费端

- 所有核心消费者改为显式手工提交 Offset：
  - `KafkaConsumerCommitHelper.commitSync + commitAsync`
  - `src/main/java/com/hmdp/utils/kafka/KafkaConsumerCommitHelper.java`
- 秒杀订单消费者改为：
  - Redis `businessId` 去重
  - MySQL 唯一索引兜底
  - 业务异常进审计
  - 系统异常转延迟重试 Topic
  - 文件：`src/main/java/com/hmdp/service/impl/VoucherOrderKafkaServiceImpl.java`
- 库存回流、优惠券通知消费者同样切到显式幂等与手工提交：
  - `src/main/java/com/hmdp/service/impl/VoucherServiceImpl.java`
  - `src/main/java/com/hmdp/service/impl/VoucherNotifyConsumer.java`

### 2.4 重试与 DLQ

- 新增重试等级与路由器：
  - `src/main/java/com/hmdp/utils/kafka/KafkaRetryLevel.java`
  - `src/main/java/com/hmdp/utils/kafka/KafkaRetryRouter.java`
- 旧的 Spring `.DLT` 方案移除为自定义统一 DLQ：
  - `src/main/java/com/hmdp/utils/kafka/DelayQueueProcessor.java`
  - `src/main/java/com/hmdp/utils/kafka/KafkaDeadLetterConsumer.java`

### 2.5 监控与告警

- 新增 Prometheus 指标依赖：
  - `pom.xml`
- DLQ 消费器暴露计数指标：
  - `app.kafka.dlq.messages.total`
- 新增飞书告警通知器：
  - `src/main/java/com/hmdp/utils/kafka/FeishuAlertNotifier.java`

### 2.6 Outbox 可观测性与 XXL-JOB

- 新增 Outbox 查询接口：
  - `GET /kafka/outbox/latest`
  - `GET /kafka/outbox/business/{businessId}`
  - 文件：`src/main/java/com/hmdp/controller/KafkaOutboxController.java`
- 新增启动提示：
  - `src/main/java/com/hmdp/utils/kafka/OutboxVisibilityRunner.java`
- 新增 XXL-JOB 执行器配置与单 Handler 入口：
  - `pom.xml`
  - `src/main/java/com/hmdp/config/XxlJobConfig.java`
  - `src/main/java/com/hmdp/job/KafkaOutboxJobHandler.java`

## 3. 业务场景落地

本次落地了两类已有业务：

### 3.1 秒杀下单

- 入口：`POST /voucher-order/seckill-kafka/{id}`
- 处理流程：
  1. Redis Lua 预扣库存与一人一单校验
  2. 写入 Outbox
  3. Outbox 异步投递 `seckill.orders`
  4. 消费端做 Redis 去重 + MySQL 唯一索引落库
  5. 系统异常转入重试 Topic，超过阈值后进入 DLQ

### 3.2 库存回流通知

- 入口：`POST /voucher/refill/{id}?stock=xx&delaySeconds=xx`
- 处理流程：
  1. 写入 Outbox
  2. 投递库存回流事件
  3. 消费后触发订阅用户唤醒
  4. 通知消息继续通过 Outbox 投递
  5. 通知消费者做幂等发送记录

### 3.3 取消后支付自动退款

- 入口：
  - `POST /voucher-order/cancel/{id}`
  - `POST /voucher-order/pay-success/{id}`
- 处理流程：
  1. 测试场景先把 `VoucherOrder` 标记为已取消
  2. 订单取消后再次收到支付成功，业务不再直接改为已支付
  3. 同事务内写入 `voucher.order.auto.refund.topic` 对应 Outbox 事件
  4. Kafka 消费端执行自动退款并触发库存回流事件

## 4. 测试结果

已通过以下定向测试：

```bash
mvn -q -Dtest=ReliableProducerTest,KafkaIdempotentAspectTest,VoucherServiceImplTest,VoucherOrderServiceImplTest test
```

## 5. 你需要手工处理的事项

### 5.1 数据库

项目当前仓库没有现成的 Outbox 表，也没有订单唯一索引。

请手工执行：

- `src/main/resources/sql/kafka_refactor.sql`
- 如果 `tb_kafka_outbox` 已经提前建好且缺少 `version` 列，再执行：
  - `src/main/resources/sql/kafka_outbox_existing_table_migration.sql`

否则以下能力无法完整工作：

- Outbox 发件箱
- MySQL 唯一索引幂等

### 5.2 XXL-JOB

仓库里现在已经接入了 `XXL-JOB Core` 依赖，并提供了执行器配置与单入口 Handler：

- `BEAN:kafkaOutboxJobHandler`

当前代码仍保留本地 `@Scheduled` 任务作为默认兜底：

- `OutboxDispatcher`
- `OutboxRetryScheduler`

你仍需要手工补齐 XXL-JOB 执行器/调度中心配置，否则 Handler 不会自动被平台调度。

### 5.3 Kafka 集群参数

你要求的生产参数/服务端参数里包含：

- 副本数 `3`
- `min.insync.replicas=2`

当前代码为了兼容本地单 Broker 环境，默认写成：

- `replication-factor=1`
- `min-insync-replicas=1`

生产环境请覆盖为：

- `app.kafka.topic.replication-factor=3`
- `app.kafka.topic.min-insync-replicas=2`

否则本地单节点 Kafka 无法成功创建这些 Topic。

### 5.4 Prometheus / Grafana / 飞书

代码已准备好：

- Actuator + Prometheus Registry
- DLQ Counter
- 飞书 Webhook 告警器

你仍需要手工完成：

- Prometheus 抓取 `/actuator/prometheus`
- Grafana 面板配置
- `app.kafka.alert.feishu-webhook` 填值

## 6. 当前取舍

- 为了不依赖外部 XXL-JOB 平台，先用 `@Scheduled` 保证重构方案在本仓库可运行。
- 为了兼容本地单 Broker，Topic 副本数默认未强制为 3；生产环境需要手工覆盖。
- 延迟重试 Topic 采用“独立 Topic + 到期后重新投递原 Topic”的方式实现。

## 7. 建议的下一步

1. 执行 `src/main/resources/sql/kafka_refactor.sql`
2. 启动应用并验证 `tb_kafka_outbox` 状态流转
3. 用 `POST /voucher-order/seckill-kafka/{id}` 验证主链路
4. 用 `GET /kafka/outbox/latest` 或 `GET /kafka/outbox/business/{businessId}` 查询 Outbox 状态流转
5. 观察 `/actuator/prometheus` 中的 `app_kafka_dlq_messages_total`
6. 配置 XXL-JOB 执行器后，绑定 `BEAN:kafkaOutboxJobHandler`
