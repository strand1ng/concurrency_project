#!/usr/bin/env python3
"""
Experiment 3: Influencer Blog Publish - Async Fan-out Test
- User with 100k followers publishes a blog
- Measures: RT, Kafka consumer lag, fan-out completion time
"""
import requests
import time
import json
import subprocess
import csv
import threading
from concurrent.futures import ThreadPoolExecutor

BASE_URL = "http://localhost:8081"
MYSQL = "/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp"

def get_token():
    with open("tests/data/tokens.csv") as f:
        reader = csv.DictReader(f)
        for row in reader:
            return row["token"]

def check_kafka_lag(group="blog-push-group"):
    """Check Kafka consumer lag"""
    try:
        result = subprocess.run(
            ["docker", "exec", "im-kafka",
             "/opt/bitnami/kafka/bin/kafka-consumer-groups.sh",
             "--bootstrap-server", "localhost:9092",
             "--group", group, "--describe"],
            capture_output=True, text=True, timeout=10
        )
        return result.stdout
    except:
        return "Unable to check Kafka lag"

def count_feed_items(user_id):
    """Count items in a user's feed (Redis ZSet)"""
    try:
        result = subprocess.run(
            ["redis-cli", "ZCARD", f"feed:{user_id}"],
            capture_output=True, text=True
        )
        return int(result.stdout.strip() or 0)
    except:
        return -1

def run_experiment_3():
    print("=" * 70)
    print("EXPERIMENT 3: Influencer Blog Publish - Async Fan-out Test")
    print("=" * 70)

    token = get_token()
    headers = {"authorization": token, "Content-Type": "application/json"}

    # Verify follower count
    follower_count = int(subprocess.run(
        [*MYSQL.split(), "-N", "-e", "SELECT COUNT(*) FROM tb_follow WHERE follow_user_id=1"],
        capture_output=True, text=True).stdout.strip() or 0)
    print(f"  User 1 has {follower_count} followers")

    # Measure blog publish response time
    print("\n  --- Test 3a: Publish Response Time ---")

    blog_payload = {
        "title": "压测博客-" + str(int(time.time())),
        "content": "这是一个用于压测Push模式的博客内容。验证从O(N)到O(1)的RT下降。" + "x" * 500,
        "images": "/imgs/blogs/blog1.jpg",
        "shopId": 1,
    }

    # Single publish request
    start = time.perf_counter()
    resp = requests.post(f"{BASE_URL}/blog", json=blog_payload, headers=headers, timeout=60)
    rt_ms = (time.perf_counter() - start) * 1000

    print(f"    Blog publish RT: {rt_ms:.1f} ms")
    print(f"    Response: {resp.json()}")

    blog_id = None
    if resp.json().get("success"):
        # Extract blog ID from the response or query DB
        result = subprocess.run(
            [*MYSQL.split(), "-N", "-e", "SELECT id FROM tb_blog ORDER BY id DESC LIMIT 1"],
            capture_output=True, text=True
        )
        blog_id = result.stdout.strip()
        print(f"    Created blog ID: {blog_id}")

    # Monitor Kafka consumer lag
    print("\n  --- Test 3b: Kafka Consumer Lag ---")
    print("    Monitoring consumer lag for 30 seconds...")

    lag_samples = []
    for i in range(6):
        time.sleep(5)
        lag = check_kafka_lag()
        lag_samples.append(lag)
        print(f"    Sample {i+1} (t={5*(i+1)}s):")
        for line in lag.split("\n")[:5]:
            if line.strip():
                print(f"      {line}")

    # Check how many followers received the feed
    print("\n  --- Test 3c: Fan-out Coverage ---")
    # Sample a few follower IDs and check their feed
    sample_ids = subprocess.run(
        [*MYSQL.split(), "-N", "-e", "SELECT user_id FROM tb_follow WHERE follow_user_id=1 LIMIT 5"],
        capture_output=True, text=True
    ).stdout.strip().split("\n")

    for uid in sample_ids:
        if uid.strip():
            count = count_feed_items(uid.strip())
            print(f"    Follower {uid.strip()}: feed has {count} items")

    # Check feed for known follower
    known_follower_feed = count_feed_items("4")
    print(f"    Known follower (user 4): feed has {known_follower_feed} items")

    # Summary
    results = {
        "follower_count": follower_count,
        "publish_rt_ms": round(rt_ms, 1),
        "blog_id": blog_id,
        "rt_is_o1": rt_ms < 500,  # Is RT close to O(1)?
        "messages": f"RT={rt_ms:.1f}ms with {follower_count} followers",
    }
    with open("tests/data/experiment_3_results.json", "w") as f:
        json.dump(results, f, indent=2, ensure_ascii=False)
    print(f"\n  Results saved to tests/data/experiment_3_results.json")

    return results

if __name__ == "__main__":
    run_experiment_3()
