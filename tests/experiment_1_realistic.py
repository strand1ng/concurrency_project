#!/usr/bin/env python3
"""
Realistic Seckill Load Test: 高竞争比场景
模拟真实秒杀: 50,000 请求抢 1,000 库存 (50:1 oversubscription)
"""
import requests
import time
import statistics
import subprocess
import threading
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed

BASE_URL = "http://localhost:8081"
VOUCHER_ID = "20"

def load_tokens(n):
    tokens = []
    with open("tests/data/all_tokens.csv") as f:
        next(f)
        for i, line in enumerate(f):
            if i >= n: break
            tokens.append(line.strip().split(",")[2])
    return tokens

def seckill(token):
    headers = {"authorization": token, "Content-Type": "application/json"}
    start = time.perf_counter()
    try:
        resp = requests.post(f"{BASE_URL}/voucher-order/seckill-kafka/{VOUCHER_ID}",
                           headers=headers, timeout=30)
        lat = (time.perf_counter() - start) * 1000
        body = resp.json()
        return lat, body.get("success"), body.get("errorMsg", "")
    except:
        return (time.perf_counter() - start) * 1000, False, "exception"

def reset():
    subprocess.run(["redis-cli", "SET", f"seckill:stock:{VOUCHER_ID}", "1000"], capture_output=True)
    subprocess.run(["redis-cli", "DEL", f"seckill:order:{VOUCHER_ID}"], capture_output=True)
    subprocess.run(["/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-e", f"DELETE FROM tb_voucher_order WHERE voucher_id={VOUCHER_ID}; UPDATE tb_seckill_voucher SET stock=1000 WHERE voucher_id={VOUCHER_ID};"], capture_output=True)

def print_pct(latencies, label):
    latencies.sort()
    n = len(latencies)
    if n == 0: return
    print(f"  {label}: n={n}, avg={statistics.mean(latencies):.1f}ms, "
          f"p50={latencies[n//2]:.1f}ms, p95={latencies[int(n*0.95)]:.1f}ms, "
          f"p99={latencies[int(n*0.99)]:.1f}ms, min={latencies[0]:.1f}ms, max={latencies[-1]:.1f}ms")

def run():
    print("=" * 70)
    print("REALISTIC HIGH-CONCURRENCY SECKILL TEST")
    print("=" * 70)

    # Phase 1: 50:1 oversubscription
    stock = 1000
    total_requests = 50000
    ratio = total_requests // stock
    tokens = load_tokens(min(total_requests, 1002))
    print(f"\n[Phase 1] {total_requests:,} 请求 抢 {stock:,} 库存 (竞争比 {ratio}:1)")

    reset()
    success_lat = []
    fail_out_lat = []
    fail_dup_lat = []
    successes = 0
    error_counts = defaultdict(int)

    start = time.perf_counter()
    with ThreadPoolExecutor(max_workers=500) as ex:
        futures = [ex.submit(seckill, tokens[i % len(tokens)]) for i in range(total_requests)]
        for f in as_completed(futures):
            lat, ok, err = f.result()
            if ok:
                successes += 1
                success_lat.append(lat)
            elif "库存不足" in str(err):
                fail_out_lat.append(lat)
                error_counts["out_of_stock"] += 1
            elif "重复" in str(err):
                fail_dup_lat.append(lat)
                error_counts["duplicate"] += 1
            else:
                error_counts[str(err)[:30]] += 1

    elapsed = time.perf_counter() - start
    tps = total_requests / elapsed

    print(f"\n  总耗时: {elapsed:.1f}s, TPS: {tps:.0f}")
    print(f"  成功: {successes}, 库存不足: {error_counts['out_of_stock']}, "
          f"重复: {error_counts['duplicate']}")

    print(f"\n  成功请求延迟:")
    print_pct(success_lat, "SUCCESS")
    print(f"\n  快速失败-库存不足 (占主导的快速路径):")
    print_pct(fail_out_lat, "OOS")
    print(f"\n  快速失败-重复下单:")
    print_pct(fail_dup_lat, "DUP")

    # Data consistency
    time.sleep(15)
    redis_stock = subprocess.run(["redis-cli", "GET", f"seckill:stock:{VOUCHER_ID}"],
        capture_output=True, text=True).stdout.strip()
    db_stock = subprocess.run(["/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp", "-N",
        "-e", f"SELECT stock FROM tb_seckill_voucher WHERE voucher_id={VOUCHER_ID}"],
        capture_output=True, text=True).stdout.strip()
    db_orders = subprocess.run(["/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp", "-N",
        "-e", f"SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id={VOUCHER_ID}"],
        capture_output=True, text=True).stdout.strip()

    print(f"\n  一致性: Redis={redis_stock}, DB_stock={db_stock}, DB_orders={db_orders}")

    # Phase 2: Sustained burst — 持续高压
    print(f"\n[Phase 2] 持续 20 秒高压 (1000 库存重置, 不限制请求数)")
    reset()
    tokens_cycle = tokens
    stop = threading.Event()
    all_lat = []

    def worker():
        idx = 0
        while not stop.is_set():
            lat, _, _ = seckill(tokens_cycle[idx % len(tokens_cycle)])
            all_lat.append(lat)
            idx += 1

    threads = []
    for _ in range(200):
        t = threading.Thread(target=worker, daemon=True)
        t.start()
        threads.append(t)

    time.sleep(20)
    stop.set()
    for t in threads:
        t.join(timeout=3)

    burst_tps = len(all_lat) / 20
    print(f"  20s 内处理 {len(all_lat):,} 请求, TPS: {burst_tps:.0f}")
    print_pct(all_lat, "ALL")

    print(f"\n{'='*70}")
    print(f"SUMMARY")
    print(f"  Phase 1 (50:1 oversubscription):")
    print(f"    TPS: {tps:.0f} ({total_requests:,} req / {elapsed:.1f}s)")
    print(f"    成功 TPS: {successes/elapsed:.0f} ({successes} orders in {elapsed:.1f}s)")
    print(f"    快速失败 TPS: {(total_requests-successes)/elapsed:.0f}")
    print(f"    Success P99: {sorted(success_lat)[int(len(success_lat)*0.99)]:.1f}ms" if success_lat else "    N/A")
    print(f"    Fail P99: {sorted(fail_out_lat)[int(len(fail_out_lat)*0.99)]:.1f}ms" if fail_out_lat else "    N/A")
    print(f"  Phase 2 (20s sustained burst):")
    print(f"    TPS: {burst_tps:.0f}")

if __name__ == "__main__":
    run()
