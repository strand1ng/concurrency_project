# Experiment 1: 秒杀下单接口压测

## 测试目标

```
POST /voucher-order/seckill-kafka/{id}
架构: Redis Lua库存预检 → Outbox发件箱 → Kafka异步写库
```

## 环境准备

### 1. 确保基础设施运行

```bash
# 检查 MySQL
/opt/homebrew/opt/mysql@8.4/bin/mysqladmin -u root -p1 ping

# 检查 Redis
redis-cli ping

# 检查 Kafka (Docker)
docker ps | grep kafka

# 检查 Spring Boot 应用
curl -s http://localhost:8081/actuator/health
```

### 2. 生成测试用户 Token

```bash
# 1002个用户Token存储在 tests/data/all_tokens.csv
python3 tests/prepare_test_data.py
```

### 3. 创建秒杀优惠券并重置状态

```bash
# 创建 voucher_id=20, stock=1000 的秒杀券
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "
INSERT INTO tb_voucher (id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status)
VALUES (20, 1, '压测专用券1000', '压测专用券-1000库存', '每人限购1张', 5000, 10000, 1, 1);
INSERT INTO tb_seckill_voucher (voucher_id, stock, begin_time, end_time)
VALUES (20, 1000, '2020-01-01 00:00:00', '2030-12-31 23:59:59');
"

# 添加测试用户到预留集合
python3 -c "
import csv, subprocess
user_ids = []
with open('tests/data/all_tokens.csv') as f:
    next(f)
    for line in f:
        user_ids.append(line.split(',')[0])
for i in range(0, len(user_ids), 500):
    subprocess.run(['redis-cli', 'SADD', 'seckill:eligible:20'] + user_ids[i:i+500], capture_output=True)
print(f'Added {len(user_ids)} users to reservation set')
"

# 重置Redis和DB状态
redis-cli SET "seckill:stock:20" "1000"
redis-cli DEL "seckill:order:20"
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "
DELETE FROM tb_voucher_order WHERE voucher_id=20;
UPDATE tb_seckill_voucher SET stock=1000 WHERE voucher_id=20;
"
```

## 运行压测

```bash
python3 scripts/experiment_1/experiment_1_seckill.py
```

## 测试过程

脚本会依次执行：

1. **并发级别100** — 100个不同用户同时抢购，等待Kafka Consumer drain后校验数据一致性
2. **并发级别200** — 200用户
3. **并发级别400** — 400用户
4. **并发级别1000** — 1000用户（接近库存上限，Tomcat线程池压力大）
5. **全量库存耗尽测试** — 1500个请求争抢1000库存，等待30秒后校验最终一致性

每轮测试前都会自动重置：
- `seckill:stock:20` → 1000
- `seckill:order:20` → 清空
- `tb_voucher_order` → 清空

### 指标采集

| 指标 | 来源 |
|------|------|
| QPS | `总请求数 / 耗时` |
| P50/P95/P99延迟 | Python `time.perf_counter()` 统计 |
| Redis库存 | `redis-cli GET seckill:stock:20` |
| DB库存 | `SELECT stock FROM tb_seckill_voucher WHERE voucher_id=20` |
| DB订单数 | `SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=20` |
| Kafka Producer Metrics | `curl http://localhost:8081/actuator/metrics/kafka.producer.*` |
| Kafka Consumer Lag | `docker exec im-kafka /opt/bitnami/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --group seckill-group --describe` |

## 输出文件

| 文件 | 说明 |
|------|------|
| `output.log` | 完整的测试过程输出 |
| `kafka_metrics.json` | Kafka Producer发送速率等指标 |
| `../../tests/data/experiment_1_results.json` | 结构化JSON结果 |
