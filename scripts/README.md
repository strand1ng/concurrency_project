# 核心接口压测 — 脚本与命令行

## 目录结构

```
scripts/
├── README.md                        # 本文件
├── experiment_1/                    # 秒杀下单接口
│   ├── README.md                    # 测试说明 + 命令行
│   ├── experiment_1_seckill.py      # 测试脚本
│   ├── output.log                   # 测试过程完整输出
│   └── kafka_metrics.json           # Kafka Producer 指标
├── experiment_2/                    # 多级缓存读取
│   ├── README.md                    # 测试说明 + 命令行
│   ├── experiment_2_blog_read.py    # 测试脚本
│   ├── output.log                   # Python测试输出
│   ├── wrk_output.log               # wrk高吞吐基准输出
│   ├── cache_metrics.json           # 缓存命中率
│   └── gc_metrics.json              # GC停顿统计
├── experiment_3/                    # 大V发布动态
│   ├── README.md                    # 测试说明 + 命令行
│   ├── experiment_3_fanout.py       # 测试脚本
│   └── output.log                   # 测试过程完整输出
├── experiment_4/                    # 并发订单冲突
│   ├── README.md                    # 测试说明 + 命令行
│   ├── experiment_4_conflict.py     # 测试脚本
│   └── output.log                   # 测试过程完整输出
└── ../tests/data/                   # 共享测试数据
    ├── all_tokens.csv               # 1002个用户Token
    ├── experiment_1_results.json    # 秒杀测试结果
    ├── experiment_2_results.json    # 缓存测试结果
    ├── experiment_3_results.json    # 发布测试结果
    └── experiment_4_results.json    # 冲突测试结果
```

## 一键运行所有实验

```bash
# 1. 准备测试数据 (仅首次)
python3 tests/prepare_test_data.py

# 2. 依次运行4个实验
python3 scripts/experiment_1/experiment_1_seckill.py 2>&1 | tee scripts/experiment_1/output.log
python3 scripts/experiment_2/experiment_2_blog_read.py 2>&1 | tee scripts/experiment_2/output.log
python3 scripts/experiment_3/experiment_3_fanout.py 2>&1 | tee scripts/experiment_3/output.log
python3 scripts/experiment_4/experiment_4_conflict.py 2>&1 | tee scripts/experiment_4/output.log

# 3. 查看详细报告
cat docs/experiments-report.md
```

## 测试工具速查

| 命令 | 用途 |
|------|------|
| `python3 scripts/experiment_X/*.py` | 运行单个实验 |
| `wrk -t4 -c100 -d30s --latency` | 纯读高吞吐基准 |
| `curl -s http://localhost:8081/cache/metrics` | 查看缓存命中率 |
| `curl -s http://localhost:8081/actuator/metrics/jvm.gc.pause` | 查看GC停顿 |
| `jstat -gc <PID> 1s` | 实时GC监控 |
| `redis-cli GET seckill:stock:20` | 查看Redis库存 |
| `redis-cli ZCARD feed:4` | 查看粉丝收件箱大小 |
| `docker exec im-kafka /opt/bitnami/kafka/bin/kafka-consumer-groups.sh ...` | 查看Kafka Lag |
| `/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp -e "..."` | 直接查询DB |
