#!/usr/bin/env python3
"""
Experiment 1: Seckill Ordering Load Test
- Redis Lua pre-check + Kafka async write
- Tests QPS limits, P95/P99 latency, data consistency
"""
import requests
import time
import threading
import json
import csv
import os
import sys
import subprocess
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed

BASE_URL = "http://localhost:8081"
MYSQL = "/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp"

def load_tokens():
    """Load tokens from csv, return list of (user_id, token) pairs"""
    tokens = []
    token_file = "tests/data/all_tokens.csv"
    if not os.path.exists(token_file):
        token_file = "tests/data/tokens.csv"
    with open(token_file) as f:
        reader = csv.DictReader(f)
        for row in reader:
            tokens.append(row["token"])
    return tokens

def seckill_request(token, voucher_id):
    """Single seckill request, returns (latency_ms, success, error_type)"""
    headers = {"authorization": token, "Content-Type": "application/json"}
    start = time.perf_counter()
    try:
        resp = requests.post(
            f"{BASE_URL}/voucher-order/seckill-kafka/{voucher_id}",
            headers=headers, timeout=30
        )
        latency = (time.perf_counter() - start) * 1000
        body = resp.json()
        if body.get("success"):
            return latency, True, None
        else:
            error_msg = body.get("errorMsg", "").lower()
            if "库存不足" in error_msg:
                return latency, False, "out_of_stock"
            elif "重复" in error_msg:
                return latency, False, "duplicate"
            else:
                return latency, False, f"other:{body.get('errorMsg', '')}"
    except Exception as e:
        latency = (time.perf_counter() - start) * 1000
        return latency, False, f"exception:{e}"

def calculate_percentiles(latencies):
    latencies.sort()
    n = len(latencies)
    if n == 0:
        return {"p50": 0, "p95": 0, "p99": 0, "avg": 0, "min": 0, "max": 0}
    return {
        "p50": round(latencies[n // 2], 1),
        "p95": round(latencies[int(n * 0.95)], 1),
        "p99": round(latencies[int(n * 0.99)], 1),
        "avg": round(sum(latencies) / n, 1),
        "min": round(latencies[0], 1),
        "max": round(latencies[-1], 1),
    }

def run_experiment_1():
    print("=" * 70)
    print("EXPERIMENT 1: Seckill Ordering Load Test")
    print("  API: POST /voucher-order/seckill-kafka/{id}")
    print("  Architecture: Redis Lua pre-check + Kafka async write")
    print("=" * 70)

    voucher_id = "20"
    tokens = load_tokens()
    print(f"  Tokens loaded: {len(tokens)}")

    if len(tokens) < 200:
        print("  ERROR: Need at least 200 tokens for proper testing!")
        return

    # Reset state
    subprocess.run(["redis-cli", "SET", f"seckill:stock:{voucher_id}", "1000"], capture_output=True)
    subprocess.run(["redis-cli", "DEL", f"seckill:order:{voucher_id}"], capture_output=True)
    subprocess.run(
        [*MYSQL.split(), "-e", f"DELETE FROM tb_voucher_order WHERE voucher_id={voucher_id}"],
        capture_output=True
    )
    subprocess.run(
        [*MYSQL.split(), "-e", f"UPDATE tb_seckill_voucher SET stock=1000 WHERE voucher_id={voucher_id}"],
        capture_output=True
    )

    stock = subprocess.run(["redis-cli", "GET", f"seckill:stock:{voucher_id}"],
                          capture_output=True, text=True).stdout.strip()
    print(f"  Initial Redis stock: {stock}")

    all_results = {}
    concurrency_levels = [100, 200, 400, 1000]  # More granular levels

    for concurrency in concurrency_levels:
        # Reset between tests
        subprocess.run(["redis-cli", "SET", f"seckill:stock:{voucher_id}", "1000"], capture_output=True)
        subprocess.run(["redis-cli", "DEL", f"seckill:order:{voucher_id}"], capture_output=True)
        subprocess.run(
            [*MYSQL.split(), "-e", f"DELETE FROM tb_voucher_order WHERE voucher_id={voucher_id}"],
            capture_output=True
        )
        subprocess.run(
            [*MYSQL.split(), "-e", f"UPDATE tb_seckill_voucher SET stock=1000 WHERE voucher_id={voucher_id}"],
            capture_output=True
        )

        print(f"\n  --- Concurrency Level: {concurrency} ---")

        latencies = []
        successes = 0
        error_types = defaultdict(int)

        start_time = time.perf_counter()
        with ThreadPoolExecutor(max_workers=min(concurrency, 400)) as executor:
            futures = []
            for i in range(concurrency):
                token_idx = i % len(tokens)
                token = tokens[token_idx]
                futures.append(executor.submit(seckill_request, token, voucher_id))

            for future in as_completed(futures):
                lat, success, error = future.result()
                latencies.append(lat)
                if success:
                    successes += 1
                else:
                    if error:
                        error_types[error] += 1

        elapsed = time.perf_counter() - start_time
        qps = concurrency / elapsed if elapsed > 0 else 0
        pcts = calculate_percentiles(latencies)

        result = {
            "concurrency": concurrency,
            "successes": successes,
            "failures": concurrency - successes,
            "qps": round(qps, 1),
            **pcts,
            "error_types": dict(error_types),
            "elapsed_sec": round(elapsed, 2),
        }

        # Wait for Kafka consumer to process
        print(f"    Waiting for Kafka consumer to drain...")
        time.sleep(5)

        # Check DB consistency
        redis_stock = int(subprocess.run(
            ["redis-cli", "GET", f"seckill:stock:{voucher_id}"],
            capture_output=True, text=True).stdout.strip() or 0)
        db_stock = int(subprocess.run(
            [*MYSQL.split(), "-N", "-e",
             f"SELECT stock FROM tb_seckill_voucher WHERE voucher_id={voucher_id}"],
            capture_output=True, text=True).stdout.strip() or 0)
        db_order_count = int(subprocess.run(
            [*MYSQL.split(), "-N", "-e",
             f"SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id={voucher_id}"],
            capture_output=True, text=True).stdout.strip() or 0)

        result["consistency"] = {
            "redis_remaining_stock": redis_stock,
            "db_stock": db_stock,
            "db_order_count": db_order_count,
            "expected_consumed": 1000 - redis_stock,
            "orders_created": db_order_count,
            "matches": db_order_count == (1000 - redis_stock) and db_order_count == successes,
        }

        all_results[str(concurrency)] = result

        print(f"    QPS: {qps:.1f}, Success: {successes}, Errors: {dict(error_types)}")
        print(f"    Latency (ms): avg={pcts['avg']}, p50={pcts['p50']}, p95={pcts['p95']}, p99={pcts['p99']}")
        print(f"    Consistency: Redis={redis_stock}, DB_stock={db_stock}, DB_orders={db_order_count}, Match={result['consistency']['matches']}")

    # Final comprehensive consistency test with full stock drain
    print(f"\n  === Full Stock Drain Test (1000 orders) ===")
    subprocess.run(["redis-cli", "SET", f"seckill:stock:{voucher_id}", "1000"], capture_output=True)
    subprocess.run(["redis-cli", "DEL", f"seckill:order:{voucher_id}"], capture_output=True)
    subprocess.run(
        [*MYSQL.split(), "-e", f"DELETE FROM tb_voucher_order WHERE voucher_id={voucher_id}"],
        capture_output=True
    )
    subprocess.run(
        [*MYSQL.split(), "-e", f"UPDATE tb_seckill_voucher SET stock=1000 WHERE voucher_id={voucher_id}"],
        capture_output=True
    )

    latencies_full = []
    successes_full = 0
    start_time = time.perf_counter()
    with ThreadPoolExecutor(max_workers=400) as executor:
        futures = []
        for i in range(1500):  # Over-subscribe to ensure full drain
            token = tokens[i % len(tokens)]
            futures.append(executor.submit(seckill_request, token, voucher_id))
        for future in as_completed(futures):
            lat, success, _ = future.result()
            latencies_full.append(lat)
            if success:
                successes_full += 1

    elapsed = time.perf_counter() - start_time
    pcts_full = calculate_percentiles(latencies_full)

    # Wait for all Kafka messages to be consumed
    print(f"    Waiting 30s for Kafka to process all {successes_full} orders...")
    time.sleep(30)

    redis_stock_final = int(subprocess.run(
        ["redis-cli", "GET", f"seckill:stock:{voucher_id}"],
        capture_output=True, text=True).stdout.strip() or 0)
    db_stock_final = int(subprocess.run(
        [*MYSQL.split(), "-N", "-e",
         f"SELECT stock FROM tb_seckill_voucher WHERE voucher_id={voucher_id}"],
        capture_output=True, text=True).stdout.strip() or 0)
    db_order_count_final = int(subprocess.run(
        [*MYSQL.split(), "-N", "-e",
         f"SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id={voucher_id}"],
        capture_output=True, text=True).stdout.strip() or 0)

    # Kafka message count
    kafka_lag = "N/A"
    try:
        kafka_lag = subprocess.run(
            ["docker", "exec", "im-kafka",
             "/opt/bitnami/kafka/bin/kafka-consumer-groups.sh",
             "--bootstrap-server", "localhost:9092",
             "--group", "seckill-group", "--describe"],
            capture_output=True, text=True, timeout=10
        ).stdout
    except: pass

    full_drain = {
        "total_requests": 1500,
        "successful_orders": successes_full,
        "elapsed_sec": round(elapsed, 2),
        "qps": round(1500 / elapsed, 1),
        "latency": pcts_full,
        "redis_stock_final": redis_stock_final,
        "db_stock_final": db_stock_final,
        "db_order_count_final": db_order_count_final,
        "redis_db_stock_match": redis_stock_final == db_stock_final,
        "absolute_consistency": (db_order_count_final == successes_full == (1000 - redis_stock_final)),
        "kafka_consumer_lag": kafka_lag[-500:] if len(kafka_lag) > 500 else kafka_lag,
    }
    all_results["full_drain"] = full_drain

    print(f"    QPS: {full_drain['qps']:.1f}, Success: {successes_full}")
    print(f"    P99 Latency: {pcts_full['p99']} ms")
    print(f"    Final: Redis={redis_stock_final}, DB_stock={db_stock_final}, DB_orders={db_order_count_final}")
    print(f"    Absolute consistency: {full_drain['absolute_consistency']}")

    with open("tests/data/experiment_1_results.json", "w") as f:
        json.dump(all_results, f, indent=2, ensure_ascii=False)
    print(f"\n  Results saved to tests/data/experiment_1_results.json")

    return all_results

if __name__ == "__main__":
    run_experiment_1()
