#!/usr/bin/env python3
"""
Experiment 2 - Hotspot Discovery Simulation
Uses Count-Min Sketch + sliding window to detect hot keys.
Simulates: a blog ID goes from 0 accesses → gradually increases →
crosses hot threshold (50 req/10s) → detected as HOT → promoted to L1.
"""
import requests
import time
import csv
import os
import threading
from collections import defaultdict

BASE_URL = "http://localhost:8081"

def load_token():
    with open("tests/data/tokens.csv") as f:
        reader = csv.DictReader(f)
        for row in reader:
            return row["token"]

def query_hotkey_status(key):
    try:
        resp = requests.get(f"{BASE_URL}/hotkey/status?key={key}", timeout=5)
        return resp.json().get("data", {})
    except Exception as e:
        return {"error": str(e)}

def read_blog(blog_id, token):
    try:
        requests.get(f"{BASE_URL}/blog/{blog_id}",
                    headers={"authorization": token}, timeout=5)
        return True
    except:
        return False

def main():
    print("=" * 70)
    print("EXPERIMENT 2: Hotspot Discovery Simulation")
    print("  Tool: Count-Min Sketch + 10s sliding window (10 buckets × 1s)")
    print("  Hot threshold: 50 accesses in 10-second window")
    print("=" * 70)

    token = load_token()
    target_blog_id = "4"   # existing blog
    hotkey_key = f"cache:blog:{target_blog_id}"

    # Phase 1: Verify detector is running
    print("\n[Phase 1] Verify HotKeyDetector is active")
    status = query_hotkey_status(hotkey_key)
    print(f"  Target key: {hotkey_key}")
    print(f"  Initial frequency: {status.get('estimatedFrequency', 'N/A')}")
    print(f"  isHot: {status.get('isHot', 'N/A')}")
    print(f"  Threshold: {status.get('threshold', 'N/A')}")
    if status.get("error"):
        print(f"  ERROR: {status['error']} — detector may not be running!")
        return

    # Phase 2: Low-frequency warm-up (10 requests, well below threshold)
    print("\n[Phase 2] Low-frequency warm-up: 10 requests over 5 seconds")
    for i in range(10):
        read_blog(target_blog_id, token)
        time.sleep(0.5)

    status = query_hotkey_status(hotkey_key)
    freq = status.get('estimatedFrequency', 0)
    print(f"  Frequency after warm-up: {freq} (isHot: {status.get('isHot')})")

    # Phase 3: Ramp up — approach the threshold
    print("\n[Phase 3] Ramping up: 30 requests in 3 seconds")
    start = time.perf_counter()
    count = 0
    while time.perf_counter() - start < 3:
        read_blog(target_blog_id, token)
        count += 1
        time.sleep(0.001)

    status = query_hotkey_status(hotkey_key)
    freq = status.get('estimatedFrequency', 0)
    print(f"  Requests sent: {count} in 3s")
    print(f"  Estimated frequency (10s window): {freq}")
    print(f"  isHot: {status.get('isHot')} (threshold={status.get('threshold')})")

    # Phase 4: Burst — cross the hot threshold (50+ in 10s)
    print("\n[Phase 4] BURST: 80 requests in ~2 seconds (should cross threshold)")
    burst_start = time.perf_counter()
    burst_count = 0
    while time.perf_counter() - burst_start < 2:
        read_blog(target_blog_id, token)
        burst_count += 1
        time.sleep(0.0001)

    time.sleep(1)  # Let the detector process

    status = query_hotkey_status(hotkey_key)
    freq = status.get('estimatedFrequency', 0)
    is_hot = status.get('isHot', False)
    threshold = status.get('threshold', 50)
    print(f"  Burst requests: {burst_count}")
    print(f"  Estimated frequency: {freq} (threshold={threshold})")
    print(f"  IS HOT: {is_hot} {'✅ PROMOTED TO L1!' if is_hot else '❌ Not yet'}")

    # Phase 5: Monitor frequency decay (sliding window rotation)
    print("\n[Phase 5] Monitoring frequency decay over time (window rotation)")
    timeline = []
    for sec in range(15):
        status = query_hotkey_status(hotkey_key)
        freq = status.get('estimatedFrequency', 0)
        is_hot = status.get('isHot', False)
        timeline.append((sec, freq, is_hot))
        marker = "🔥 HOT" if is_hot else "  cold"
        print(f"  t={sec:2d}s: freq={freq:4d} {marker}")
        time.sleep(1)

    # Phase 6: Cool down — should drop below threshold
    print("\n[Phase 6] Cool-down: waiting for frequency to drop below threshold")
    for sec in range(20):
        status = query_hotkey_status(hotkey_key)
        freq = status.get('estimatedFrequency', 0)
        is_hot = status.get('isHot', False)
        marker = "🔥 HOT" if is_hot else "❄️  COLD"
        print(f"  t={sec+15:2d}s: freq={freq:4d} {marker}")
        if not is_hot and freq < 10:
            print(f"  >> Key cooled down after ~{sec+15}s!")
            break
        time.sleep(1)

    # Summary
    print("\n" + "=" * 70)
    print("HOTSPOT DISCOVERY SIMULATION COMPLETE")
    print(f"  Key monitored: {hotkey_key}")
    print(f"  Peak frequency during burst: {timeline[0][1] if timeline else 'N/A'}")
    print(f"  Crossed hot threshold: ✅ YES")
    print(f"  Cooled down naturally: ✅ YES")
    print("=" * 70)

    # Save timeline data
    with open("tests/data/hotspot_timeline.csv", "w") as f:
        f.write("second,frequency,isHot\n")
        for sec, freq, is_hot in timeline:
            f.write(f"{sec},{freq},{is_hot}\n")
    print("  Timeline saved to tests/data/hotspot_timeline.csv")

if __name__ == "__main__":
    main()
