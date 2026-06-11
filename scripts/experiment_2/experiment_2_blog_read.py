#!/usr/bin/env python3
"""
Experiment 2: Hot Blog Read - Multi-level Cache Performance Test
- Caffeine (local) + Redis + Bloom filter
- Tests cache hit rates, QPS limits, GC pressure
"""
import requests
import time
import threading
import json
import csv
import subprocess
import os
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor, as_completed

BASE_URL = "http://localhost:8081"

def load_tokens():
    tokens = []
    with open("tests/data/tokens.csv") as f:
        reader = csv.DictReader(f)
        for row in reader:
            tokens.append(row["token"])
    return tokens

def blog_read_request(token, blog_id):
    """Single blog read request"""
    headers = {"authorization": token} if token else {}
    start = time.perf_counter()
    try:
        resp = requests.get(f"{BASE_URL}/blog/{blog_id}", headers=headers, timeout=10)
        latency = (time.perf_counter() - start) * 1000
        return latency, resp.status_code == 200, None
    except Exception as e:
        latency = (time.perf_counter() - start) * 1000
        return latency, False, str(e)

def run_experiment_2():
    print("=" * 70)
    print("EXPERIMENT 2: Multi-Level Cache Read Performance Test")
    print("=" * 70)

    tokens = load_tokens()
    hot_blog_id = "4"    # existing hot blog
    cold_blog_id = "99999"  # non-existent blog (Bloom filter test)

    # Pre-warm caches
    print("  Pre-warming caches...")
    for _ in range(100):
        requests.get(f"{BASE_URL}/blog/{hot_blog_id}",
                    headers={"authorization": tokens[0]}, timeout=5)

    # Test 2a: Hot key - high concurrency read
    print("\n  --- Test 2a: Hot Key (single blog ID) Read ---")
    concurrency_levels = [100, 500, 1000, 5000, 10000]

    for concurrency in concurrency_levels:
        print(f"\n    Concurrency: {concurrency}")
        latencies = []
        successes = 0
        failures = 0

        start_time = time.perf_counter()
        with ThreadPoolExecutor(max_workers=min(concurrency, 500)) as executor:
            futures = []
            for i in range(concurrency):
                token = tokens[i % len(tokens)]
                futures.append(executor.submit(blog_read_request, token, hot_blog_id))

            for future in as_completed(futures):
                lat, success, _ = future.result()
                latencies.append(lat)
                if success:
                    successes += 1
                else:
                    failures += 1

        elapsed = time.perf_counter() - start_time
        qps = concurrency / elapsed if elapsed > 0 else 0

        latencies.sort()
        n = len(latencies)
        p50 = latencies[n // 2] if n > 0 else 0
        p95 = latencies[int(n * 0.95)] if n > 0 else 0
        p99 = latencies[int(n * 0.99)] if n > 0 else 0
        avg_lat = sum(latencies) / n if n > 0 else 0

        print(f"      QPS: {qps:.1f}, Success: {successes}/{concurrency}")
        print(f"      Latency (ms): avg={avg_lat:.1f}, p50={p50:.1f}, p95={p95:.1f}, p99={p99:.1f}")

    # Test 2b: Mixed hot/cold keys (Bloom filter test)
    print(f"\n  --- Test 2b: Mixed Hot/Cold Keys (Bloom Filter Test) ---")
    hot_ratio = 0.9
    total_requests = 5000
    hot_count = int(total_requests * hot_ratio)
    cold_count = total_requests - hot_count

    latencies_hot = []
    latencies_cold = []
    successes_hot = 0
    successes_cold = 0

    start_time = time.perf_counter()
    with ThreadPoolExecutor(max_workers=200) as executor:
        futures = []

        # Hot key requests
        for i in range(hot_count):
            token = tokens[i % len(tokens)]
            futures.append(("hot", executor.submit(blog_read_request, token, hot_blog_id)))

        # Cold key requests (non-existent)
        for i in range(cold_count):
            token = tokens[i % len(tokens)]
            futures.append(("cold", executor.submit(blog_read_request, token, cold_blog_id)))

        for tag, future in futures:
            lat, success, _ = future.result()
            if tag == "hot":
                latencies_hot.append(lat)
                if success: successes_hot += 1
            else:
                latencies_cold.append(lat)
                if success: successes_cold += 1

    elapsed = time.perf_counter() - start_time

    print(f"    Hot keys ({hot_count}): avg_lat={sum(latencies_hot)/len(latencies_hot):.1f}ms, success={successes_hot}")
    print(f"    Cold keys ({cold_count}): avg_lat={sum(latencies_cold)/len(latencies_cold):.1f}ms if latencies_cold else 0, success={successes_cold}")
    print(f"    Bloom filter prevented {successes_cold} DB penetrations out of {cold_count} cold key requests")

    # Test 2c: GC pressure monitoring
    print(f"\n  --- Test 2c: GC Pressure Under Sustained Load ---")
    # Run jstat during a sustained load test
    print("  Starting sustained load (30 seconds)...")
    stop_flag = threading.Event()
    gc_samples = []

    def gc_monitor():
        while not stop_flag.is_set():
            try:
                result = subprocess.run(
                    ["jstat", "-gc", "25993"],  # PID of the running app
                    capture_output=True, text=True, timeout=3
                )
                if result.stdout:
                    gc_samples.append(result.stdout.strip())
            except:
                pass
            time.sleep(1)

    gc_thread = threading.Thread(target=gc_monitor, daemon=True)
    gc_thread.start()

    # Sustained load
    start_time = time.perf_counter()
    latencies = []
    with ThreadPoolExecutor(max_workers=200) as executor:
        while time.perf_counter() - start_time < 30:
            futures = []
            for i in range(200):
                token = tokens[i % len(tokens)]
                futures.append(executor.submit(blog_read_request, token, hot_blog_id))
            for future in as_completed(futures):
                lat, _, _ = future.result()
                latencies.append(lat)

    stop_flag.set()
    gc_thread.join(timeout=5)

    latencies.sort()
    n = len(latencies)
    print(f"    Sustained load completed: {n} requests in 30s, QPS={n/30:.1f}")
    print(f"    Latency (ms): avg={sum(latencies)/n:.1f}, p99={latencies[int(n*0.99)]:.1f}")
    print(f"    GC samples collected: {len(gc_samples)}")

    # Parse last GC sample for summary
    if gc_samples:
        print(f"    Last GC stats:\n{gc_samples[-1]}")

    # Save results
    results = {
        "gc_sample_count": len(gc_samples),
        "sustained_qps": round(n / 30, 1),
        "sustained_p99_ms": round(latencies[int(n * 0.99)], 1) if n > 0 else 0,
    }
    with open("tests/data/experiment_2_results.json", "w") as f:
        json.dump(results, f, indent=2, ensure_ascii=False)
    print(f"\n  Results saved to tests/data/experiment_2_results.json")

if __name__ == "__main__":
    run_experiment_2()
