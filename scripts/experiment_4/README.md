# Experiment 4: 并发订单冲突 — 乐观锁压测

## 测试目标

```
POST /voucher-order/cancel/{orderId}        (取消订单)
POST /voucher-order/pay-success/{orderId}    (支付成功回调)

验证: MyBatis-Plus 乐观锁在并发更新同一订单时的表现
```

## 环境准备

### 1. 确保存在可测试的订单

```bash
# 检查现有订单 (status=1 表示待支付)
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "
SELECT id, user_id, voucher_id, status, create_time
FROM tb_voucher_order
WHERE status=1
ORDER BY id DESC LIMIT 20;
"

# 如无订单，先运行实验1创建订单
python3 scripts/experiment_1/experiment_1_seckill.py
```

### 2. 获取有效Token

```bash
TOKEN=$(head -2 tests/data/all_tokens.csv | tail -1 | cut -d',' -f3)
echo "Token: $TOKEN"
```

### 3. 重置测试订单状态

```bash
# 将测试订单状态重置为1 (待支付)
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "
UPDATE tb_voucher_order SET status=1 WHERE id IN (订单ID列表);
"
```

## 运行压测

```bash
python3 scripts/experiment_4/experiment_4_conflict.py
```

## 测试过程

1. **单对冲突测试** — 5个不同订单，每个订单同时发起 Cancel + Pay-Success（使用 `threading.Barrier` 同步启动）
2. **高并发冲突测试** — 1个订单 × 50对并发请求，统计成功/失败率

## 辅助命令

### 直接测试Cancel接口

```bash
ORDER_ID="597298829817026221"
curl -s -X POST "http://localhost:8081/voucher-order/cancel/$ORDER_ID" \
  -H "authorization: $TOKEN" \
  -H "Content-Type: application/json"
```

### 直接测试Pay-Success接口

```bash
ORDER_ID="597298829817026221"
curl -s -X POST "http://localhost:8081/voucher-order/pay-success/$ORDER_ID" \
  -H "authorization: $TOKEN" \
  -H "Content-Type: application/json"
```

### 手动制造并发冲突

```bash
# 使用两个后台进程同时发送请求
ORDER_ID="597298829817026221"
# 先重置状态
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e \
  "UPDATE tb_voucher_order SET status=1 WHERE id=$ORDER_ID;"

# 同时发起两个请求
curl -s -X POST "http://localhost:8081/voucher-order/cancel/$ORDER_ID" \
  -H "authorization: $TOKEN" -H "Content-Type: application/json" &
curl -s -X POST "http://localhost:8081/voucher-order/pay-success/$ORDER_ID" \
  -H "authorization: $TOKEN" -H "Content-Type: application/json" &
wait

# 查看最终状态
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -N -e \
  "SELECT id, status FROM tb_voucher_order WHERE id=$ORDER_ID;"
```

### 检查订单表结构（确认是否有version字段）

```bash
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "DESC tb_voucher_order;"
```

### 检查HikariCP连接池状态

```bash
curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.active | python3 -m json.tool
curl -s http://localhost:8081/actuator/metrics/hikaricp.connections.pending | python3 -m json.tool
```

## 输出文件

| 文件 | 说明 |
|------|------|
| `output.log` | 完整的测试过程输出 |
| `../../tests/data/experiment_4_results.json` | 结构化JSON结果 |
