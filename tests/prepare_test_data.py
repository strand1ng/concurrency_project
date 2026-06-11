#!/usr/bin/env python3
"""
Prepare test data for the 4 core API experiments:
1. Seckill ordering - voucher with 1000 stock + auth tokens
2. Hot blog read - pre-warm blog cache
3. Influencer blog publish - user with 100k followers
4. Concurrent order conflict - test orders

Usage: python3 tests/prepare_test_data.py
"""

import requests
import time
import json
import csv
import os

BASE_URL = "http://localhost:8081"
MYSQL_CMD = "/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp"

def api_post(path, data=None, headers=None):
    url = f"{BASE_URL}{path}"
    h = {"Content-Type": "application/json"}
    if headers:
        h.update(headers)
    r = requests.post(url, json=data, headers=h)
    return r.json()

def api_get(path, headers=None):
    url = f"{BASE_URL}{path}"
    r = requests.get(url, headers=headers or {})
    return r.json()

def get_token(phone):
    """Get auth token for a user by phone."""
    # First send verification code
    requests.post(f"{BASE_URL}/user/code?phone={phone}")
    time.sleep(0.1)

    # The code is stored in Redis. Let's get it directly.
    import subprocess
    result = subprocess.run(
        ["redis-cli", "GET", f"login:code:{phone}"],
        capture_output=True, text=True
    )
    code = result.stdout.strip()
    if not code:
        print(f"  Could not get code for {phone}, trying default 000000")
        code = "000000"

    # Login with code
    resp = api_post("/user/login", {"phone": phone, "code": code})
    if resp.get("success"):
        return resp["data"]
    else:
        print(f"  Login failed for {phone}: {resp}")
        return None

def main():
    os.makedirs("tests/data", exist_ok=True)
    tokens = {}

    print("=" * 60)
    print("PREPARING TEST DATA")
    print("=" * 60)

    # ============================================================
    # 1. Prepare auth tokens for test users
    # ============================================================
    print("\n[1/5] Generating auth tokens...")
    test_phones = [
        "13686869696",  # id=1 小鱼同学
        "13838411438",  # id=2 可可今天不吃肉
        "13456789011",  # id=4
        "13456789001",  # id=5
        "13456762069",  # id=6
    ]

    for phone in test_phones:
        token = get_token(phone)
        if token:
            tokens[phone] = token
            print(f"  {phone} -> token: {token[:20]}...")

    # Also generate tokens for batch users (id 1010+)
    batch_phones = [
        "13800138000",  # id=1010
        "13320034528",  # id=1011
        "17600000000",  # id=1012
        "17600000001",  # id=1013
        "17600000002",  # id=1014
    ]
    for phone in batch_phones:
        token = get_token(phone)
        if token:
            tokens[phone] = token
            print(f"  {phone} -> token: {token[:20]}...")

    # Save tokens
    with open("tests/data/tokens.csv", "w") as f:
        f.write("phone,token\n")
        for phone, token in tokens.items():
            f.write(f"{phone},{token}\n")
    print(f"  Saved {len(tokens)} tokens to tests/data/tokens.csv")

    # ============================================================
    # 2. Create seckill voucher with 1000 stock
    # ============================================================
    print("\n[2/5] Creating seckill voucher with 1000 stock...")
    import subprocess

    # Create a voucher first
    subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-e", """
        INSERT INTO tb_voucher (shop_id, title, sub_title, rules, pay_value, actual_value, type, status)
        VALUES (1, '压测专用券', '压测专用券-1000库存', '每人限购1张', 5000, 10000, 1, 1)
        ON DUPLICATE KEY UPDATE title=title;
        """
    ], capture_output=True)

    # Get the voucher id
    result = subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-N", "-e", "SELECT id FROM tb_voucher ORDER BY id DESC LIMIT 1;"
    ], capture_output=True, text=True)
    voucher_id = result.stdout.strip()
    print(f"  Created voucher id={voucher_id}")

    # Create seckill voucher with 1000 stock
    subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-e", f"""
        INSERT INTO tb_seckill_voucher (voucher_id, stock, begin_time, end_time)
        VALUES ({voucher_id}, 1000, '2020-01-01 00:00:00', '2030-12-31 23:59:59')
        ON DUPLICATE KEY UPDATE stock=1000;
        """
    ], capture_output=True)

    # Initialize Redis stock key
    subprocess.run(
        ["redis-cli", "SET", f"seckill:stock:{voucher_id}", "1000"],
        capture_output=True
    )
    print(f"  Redis stock key seckill:stock:{voucher_id} set to 1000")

    # Save voucher id for testing
    with open("tests/data/seckill_voucher_id.txt", "w") as f:
        f.write(voucher_id)
    print(f"  Saved voucher_id={voucher_id} to tests/data/seckill_voucher_id.txt")

    # ============================================================
    # 3. Prepare blog data (ensure blogs exist for cache testing)
    # ============================================================
    print("\n[3/5] Preparing blog data...")
    # Check existing blogs
    result = subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-N", "-e", "SELECT GROUP_CONCAT(id) FROM tb_blog;"
    ], capture_output=True, text=True)
    blog_ids = result.stdout.strip().split(",") if result.stdout.strip() else []
    print(f"  Existing blog IDs: {blog_ids}")

    # Pre-warm blog caches by calling GET /blog/{id} with auth
    if blog_ids:
        token = list(tokens.values())[0]
        headers = {"authorization": token}
        for bid in blog_ids[:3]:
            resp = requests.get(f"{BASE_URL}/blog/{bid}", headers=headers)
            print(f"  Pre-warmed blog {bid}: HTTP {resp.status_code}")

    # Save blog id for hot read test
    if blog_ids:
        with open("tests/data/blog_ids.txt", "w") as f:
            f.write("\n".join(blog_ids))
        print(f"  Saved blog IDs to tests/data/blog_ids.txt")

    # ============================================================
    # 4. Create 100k followers for influencer test
    # ============================================================
    print("\n[4/5] Creating 100,000 followers for influencer test...")

    # First, ensure we have enough users (we need user_id=1 as the influencer, and 100k followers)
    # Check current user count
    result = subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-N", "-e", "SELECT MAX(id) FROM tb_user;"
    ], capture_output=True, text=True)
    max_user_id = int(result.stdout.strip()) if result.stdout.strip() else 0
    print(f"  Max user ID: {max_user_id}")

    # Check existing followers for user 1
    result = subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-N", "-e", "SELECT COUNT(*) FROM tb_follow WHERE follow_user_id=1;"
    ], capture_output=True, text=True)
    existing_followers = int(result.stdout.strip()) if result.stdout.strip() else 0
    print(f"  User 1 has {existing_followers} existing followers")

    needed = 100_000 - existing_followers
    if needed > 0:
        print(f"  Need to create {needed} more followers (this may take a while)...")

        # Create users and follows in batches
        batch_size = 5000
        created = 0
        next_user_id = max_user_id + 1

        while created < needed:
            batch = min(batch_size, needed - created)
            values_user = []
            values_follow = []

            for i in range(batch):
                uid = next_user_id + i
                phone = f"199{uid:08d}"[:11]
                values_user.append(
                    f"({uid}, '{phone}', 'fan_{uid}', '')"
                )
                values_follow.append(
                    f"(0, {uid}, 1, NOW())"
                )

            # Insert users
            user_sql = "INSERT INTO tb_user (id, phone, nick_name, icon) VALUES " + ", ".join(values_user)
            subprocess.run([
                "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
                "-e", user_sql
            ], capture_output=True)

            # Insert follows
            follow_sql = "INSERT INTO tb_follow (id, user_id, follow_user_id, create_time) VALUES " + ", ".join(values_follow)
            subprocess.run([
                "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
                "-e", follow_sql
            ], capture_output=True)

            created += batch
            next_user_id += batch
            print(f"  Progress: {created}/{needed} followers created")

        # Set follower count in Redis for the influencer
        subprocess.run(
            ["redis-cli", "SET", "followers:count:1", str(100000)],
            capture_output=True
        )
        print(f"  Redis followers:count:1 set to 100000")
    else:
        print(f"  Already have enough followers ({existing_followers})")

    # ============================================================
    # 5. Create test orders for concurrent conflict test
    # ============================================================
    print("\n[5/5] Creating test orders for concurrent conflict test...")

    # Create a few orders with known IDs for testing
    # Use the token from a test user
    if tokens:
        phone1 = list(tokens.keys())[0]
        token1 = tokens[phone1]
        headers1 = {"authorization": token1}

        # Create test orders by placing seckill orders
        # First add user to reservation set
        redis_cli = ["redis-cli"]
        subprocess.run(
            redis_cli + ["SADD", f"seckill:eligible:{voucher_id}", "1"],
            capture_output=True
        )

        # Try to create a few orders
        for i in range(5):
            resp = requests.post(f"{BASE_URL}/voucher-order/seckill/{voucher_id}", headers=headers1)
            print(f"  Seckill attempt {i+1}: {resp.json()}")

    # Save test order IDs
    result = subprocess.run([
        "/opt/homebrew/opt/mysql@8.4/bin/mysql", "-u", "root", "-p1", "hmdp",
        "-N", "-e", "SELECT GROUP_CONCAT(id) FROM tb_voucher_order ORDER BY id DESC LIMIT 5;"
    ], capture_output=True, text=True)
    order_ids = result.stdout.strip()
    if order_ids:
        with open("tests/data/order_ids.txt", "w") as f:
            f.write(order_ids)
        print(f"  Saved order IDs: {order_ids}")

    print("\n" + "=" * 60)
    print("TEST DATA PREPARATION COMPLETE")
    print("=" * 60)
    print(f"  Tokens:     tests/data/tokens.csv")
    print(f"  Voucher ID: tests/data/seckill_voucher_id.txt")
    print(f"  Blog IDs:   tests/data/blog_ids.txt")
    print(f"  Order IDs:  tests/data/order_ids.txt")

if __name__ == "__main__":
    main()
