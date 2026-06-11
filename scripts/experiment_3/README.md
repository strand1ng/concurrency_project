# Experiment 3: 大V发布动态 — 异步Fan-out压测

## 测试目标

```
POST /blog
架构: 发布→DB写入→Outbox事件→Kafka→消费者推送至粉丝收件箱(Redis ZSet)
```

## 环境准备

### 1. 确保大V (user_id=1) 拥有100k粉丝

```bash
# 检查粉丝数量
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -N -e \
  "SELECT COUNT(*) FROM tb_follow WHERE follow_user_id=1;"

# 如果不足100k，运行准备脚本创建粉丝
python3 tests/prepare_test_data.py
```

### 2. 获取大V的登录Token

```bash
# user_id=1 的手机号是 13686869696
curl -s "http://localhost:8081/user/code?phone=13686869696"
# 等验证码写入Redis后
CODE=$(redis-cli GET "login:code:13686869696")
TOKEN=$(curl -s -X POST "http://localhost:8081/user/login" \
  -H "Content-Type: application/json" \
  -d "{\"phone\":\"13686869696\",\"code\":\"$CODE\"}" | python3 -c "import sys,json; print(json.load(sys.stdin)['data'])")
echo "Token: $TOKEN"
```

### 3. 检查Kafka Topic和Consumer Group

```bash
# 列出Topics
docker exec im-kafka /opt/bitnami/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --list | grep blog

# 检查Consumer Group
docker exec im-kafka /opt/bitnami/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --group blog-push-send-group --describe
```

## 运行压测

```bash
python3 scripts/experiment_3/experiment_3_fanout.py
```

## 测试过程

1. **发布博客** — 大V(user_id=1)发布一篇博客，测量HTTP接口返回时间(RT)
2. **监控Kafka Lag** — 发布后每5秒检查一次Consumer Group Lag，持续30秒
3. **验证粉丝收件箱** — 随机抽取5个粉丝 + 已知粉丝(user 4)，检查其Redis feed ZSet

## 辅助命令

### 直接测试发布接口

```bash
TOKEN=$(head -1 tests/data/tokens.csv | tail -1 | cut -d',' -f2)
curl -s -X POST "http://localhost:8081/blog" \
  -H "authorization: $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"title":"压测博客标题","content":"压测内容","images":"test.jpg","shopId":1}'
```

### 检查Outbox消息状态

```bash
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "
SELECT id, business_id, event_type, status,
       LENGTH(payload) as payload_bytes,
       create_time
FROM tb_kafka_outbox
WHERE event_type='BLOG_PUSH_FANS'
ORDER BY id DESC LIMIT 5;
"
```

### 检查粉丝收件箱

```bash
# 检查特定粉丝的feed
redis-cli ZCARD "feed:4"      # ZSet大小
redis-cli ZRANGE "feed:4" 0 -1 WITHSCORES  # 内容列表
```

### 监控Kafka Consumer Lag (正确group名)

```bash
# 正确的 group 名是 blog-push-send-group (不是 blog-push-group)
docker exec im-kafka /opt/bitnami/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 \
  --group blog-push-send-group --describe
```

## 输出文件

| 文件 | 说明 |
|------|------|
| `output.log` | 完整的测试过程输出 |
| `../../tests/data/experiment_3_results.json` | 结构化JSON结果 |
