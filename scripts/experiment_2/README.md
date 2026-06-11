# Experiment 2: 多级缓存热点读取压测

## 测试目标

```
GET /blog/{id}
架构: Caffeine(L1) → Redis(L2) → 布隆过滤器(防穿透) → MySQL
```

## 环境准备

### 1. 确保博客数据存在

```bash
# 检查现有博客
/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -N -e "SELECT id, title FROM tb_blog LIMIT 10;"

# 如果没有博客数据，通过API创建
TOKEN=$(head -2 tests/data/all_tokens.csv | tail -1 | cut -d',' -f3)
curl -s -X POST "http://localhost:8081/blog" \
  -H "authorization: $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"title":"热点博客","content":"热点博客内容用于压测","images":"test.jpg","shopId":1}'
```

### 2. 预热缓存

```bash
# 对热点博客发起100次请求预热Caffeine+Redis
TOKEN=$(head -2 tests/data/all_tokens.csv | tail -1 | cut -d',' -f3)
for i in $(seq 1 100); do
  curl -s -o /dev/null "http://localhost:8081/blog/4" -H "authorization: $TOKEN"
done
echo "Cache warmed"
```

### 3. 检查缓存初始状态

```bash
curl -s http://localhost:8081/cache/metrics | python3 -m json.tool
```

## 运行压测

### Python 并发测试

```bash
python3 scripts/experiment_2/experiment_2_blog_read.py
```

测试包含3个子场景：

- **Test 2a**: 热点Key单一ID读取 — 5个并发级别 (100, 500, 1000, 5000, 10000)
- **Test 2b**: 混合同一热点Key + 冷Key (90%/10%) — 验证布隆过滤器拦截效果
- **Test 2c**: 30秒持续负载 + GC监控 — jstat实时采样，观察GC对P99的影响

### wrk 高吞吐基准测试

```bash
TOKEN=$(head -2 tests/data/all_tokens.csv | tail -1 | cut -d',' -f3)
wrk -t4 -c100 -d30s --latency \
  -H "authorization: $TOKEN" \
  "http://localhost:8081/blog/4"
```

参数说明:
- `-t4`: 4个线程
- `-c100`: 100个并发连接
- `-d30s`: 持续30秒
- `--latency`: 输出延迟分布

### GC 监控 (jstat)

```bash
# 在压测期间，另开终端执行
jstat -gc $(jps | grep HmDianPingApplication | awk '{print $1}') 1s
```

输出列说明:
- S0C/S1C: Survivor区容量
- EC/EU: Eden区容量/使用
- OC/OU: Old Gen容量/使用
- YGC/YGCT: Young GC次数/时间
- FGC/FGCT: Full GC次数/时间
- CGC/CGCT: Concurrent GC次数/时间

### 缓存指标采集

```bash
# 实时缓存命中率
curl -s http://localhost:8081/cache/metrics | python3 -m json.tool

# GC停顿时间
curl -s http://localhost:8081/actuator/metrics/jvm.gc.pause | python3 -m json.tool

# JVM内存使用
curl -s http://localhost:8081/actuator/metrics/jvm.memory.used | python3 -m json.tool
```

## 输出文件

| 文件 | 说明 |
|------|------|
| `output.log` | Python并发测试完整输出 |
| `wrk_output.log` | wrk 30秒持续负载结果 |
| `cache_metrics.json` | 最终缓存命中率 (L1/L2/Penetration) |
| `gc_metrics.json` | GC停顿时间统计 |
| `../../tests/data/experiment_2_results.json` | 结构化JSON结果 |
