#!/usr/bin/env python3
"""
Experiment 4 v3 — Comprehensive State Machine Test

State machine:
  (PENDING, UNPAID) --pay--> (PAID, PAID)
  (PENDING, UNPAID) --cancel--> (CANCELED, UNPAID)
  (PAID, PAID) --cancel--> (CANCELED, REFUNDING) --refund--> (CANCELED, FULLY_REFUNDED)
  (PAID, PAID) --partial-refund--> (COMPLETED, PARTIAL_REFUNDED)
"""
import requests, time, json, subprocess, csv, threading
from concurrent.futures import ThreadPoolExecutor, as_completed

BASE_URL = "http://localhost:8081"
MYSQL = "/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp"

def get_token():
    with open("tests/data/tokens.csv") as f:
        return list(csv.DictReader(f))[0]["token"]

def query_order(order_id):
    result = subprocess.run([*MYSQL.split(), "-N", "-e",
        f"SELECT order_status, pay_status, version FROM tb_voucher_order WHERE id={order_id}"],
        capture_output=True, text=True)
    parts = result.stdout.strip().split("\t")
    if len(parts) >= 3:
        mapping = {1:"PENDING",2:"PAID",3:"CANCELED",4:"COMPLETED"}
        pay_map = {1:"UNPAID",2:"PAYING",3:"PAID",4:"REFUNDING",5:"FULLY_REFUNDED",6:"PARTIAL_REFUNDED"}
        os_code = int(parts[0])
        ps_code = int(parts[1])
        return f"{mapping.get(os_code,'?')}({os_code}), {pay_map.get(ps_code,'?')}({ps_code}), v{parts[2]}"
    return "N/A"

def main():
    print("=" * 70)
    print("EXPERIMENT 4 v3: Comprehensive State Machine Test")
    print("=" * 70)

    token = get_token()
    headers = {"authorization": token, "Content-Type": "application/json"}

    # Create test orders via seckill
    redis_cli = ["redis-cli"]
    subprocess.run(redis_cli + ["SET", "seckill:stock:20", "1000"], capture_output=True)
    subprocess.run(redis_cli + ["DEL", "seckill:order:20"], capture_output=True)
    subprocess.run([*MYSQL.split(), "-e", "DELETE FROM tb_voucher_order WHERE voucher_id=20"], capture_output=True)
    subprocess.run([*MYSQL.split(), "-e", "UPDATE tb_seckill_voucher SET stock=1000 WHERE voucher_id=20"], capture_output=True)

    # Ensure user in reservation set
    subprocess.run(redis_cli + ["SADD", "seckill:eligible:20", "1"], capture_output=True)

    order_ids = []
    for _ in range(10):
        resp = requests.post(f"{BASE_URL}/voucher-order/seckill-kafka/20", headers=headers, timeout=10)
        if resp.json().get("success"):
            # Need to query DB for the order — seckill-kafka returns just orderId
            pass
    time.sleep(5)  # Wait for Kafka

    result = subprocess.run([*MYSQL.split(), "-N", "-e",
        "SELECT id FROM tb_voucher_order WHERE voucher_id=20 ORDER BY id DESC LIMIT 10"],
        capture_output=True, text=True)
    order_ids = [x.strip() for x in result.stdout.strip().split("\n") if x.strip()]

    if not order_ids:
        print("ERROR: No test orders created!")
        return

    # Use the single order — reset between scenarios
    oid = order_ids[0]
    print(f"Test order: {oid}")

    test_results = []

    # Helper: reset order to a specific state
    def reset(os_code, ps_code):
        subprocess.run([*MYSQL.split(), "-e",
            f"UPDATE tb_voucher_order SET order_status={os_code}, pay_status={ps_code}, version=0 WHERE id={oid}"],
            capture_output=True)

    # Scenario 1: 用户下单未支付
    reset(1, 1)
    state = query_order(oid)
    print(f"\n[S1] 用户下单未支付: {state}")
    test_results.append({"scenario": "用户下单未支付", "state": state})

    # Scenario 2: 用户支付成功
    reset(1, 1)
    resp = requests.post(f"{BASE_URL}/voucher-order/pay-success/{oid}", headers=headers, timeout=10)
    state = query_order(oid)
    print(f"[S2] 用户支付成功: {state} | API: {resp.json()}")
    test_results.append({"scenario": "用户支付成功", "state": state, "api": resp.json()})

    # Scenario 3: 用户取消未支付订单
    reset(1, 1)
    resp = requests.post(f"{BASE_URL}/voucher-order/cancel/{oid}", headers=headers, timeout=10)
    state = query_order(oid)
    print(f"[S3] 用户取消未支付订单: {state} | API: {resp.json()}")
    test_results.append({"scenario": "用户取消未支付订单", "state": state, "api": resp.json()})

    # Scenario 4: 用户取消已支付订单(需要退款)
    reset(2, 3)
    resp = requests.post(f"{BASE_URL}/voucher-order/cancel/{oid}", headers=headers, timeout=10)
    state = query_order(oid)
    print(f"[S4] 用户取消已支付订单: {state} | API: {resp.json()}")
    test_results.append({"scenario": "用户取消已支付订单(需退款)", "state": state, "api": resp.json()})

    # Scenario 5: 支付回调处理中 → 成功
    reset(1, 1)
    resp = requests.post(f"{BASE_URL}/voucher-order/pay-success/{oid}", headers=headers, timeout=10)
    state = query_order(oid)
    print(f"[S5] 支付回调处理成功: {state} | API: {resp.json()}")
    test_results.append({"scenario": "支付回调处理成功", "state": state, "api": resp.json()})

    # Scenario 6: 乐观锁冲突 — 并发 Cancel + Pay
    reset(1, 1)
    results = {}
    barrier = threading.Barrier(2, timeout=5)
    def do_cancel():
        barrier.wait()
        r = requests.post(f"{BASE_URL}/voucher-order/cancel/{oid}", headers=headers, timeout=10)
        results["cancel"] = r.json()
    def do_pay():
        barrier.wait()
        r = requests.post(f"{BASE_URL}/voucher-order/pay-success/{oid}", headers=headers, timeout=10)
        results["pay"] = r.json()
    t1 = threading.Thread(target=do_cancel); t2 = threading.Thread(target=do_pay)
    t1.start(); t2.start(); t1.join(timeout=10); t2.join(timeout=10)
    state = query_order(oid)
    print(f"[S6] 并发冲突: {state}")
    print(f"     Cancel: {results.get('cancel')}")
    print(f"     Pay:    {results.get('pay')}")
    test_results.append({"scenario": "并发冲突(Cancel+Pay)", "state": state,
        "cancel": results.get("cancel"), "pay": results.get("pay")})

    # Scenario 7: 重复取消拦截
    reset(3, 1)
    resp = requests.post(f"{BASE_URL}/voucher-order/cancel/{oid}", headers=headers, timeout=10)
    state = query_order(oid)
    print(f"[S7] 重复取消拦截: {state} | API: {resp.json()}")
    test_results.append({"scenario": "重复取消拦截", "state": state, "api": resp.json()})

    # Scenario 8: 已完成订单不可取消
    reset(4, 3)
    resp = requests.post(f"{BASE_URL}/voucher-order/cancel/{oid}", headers=headers, timeout=10)
    state = query_order(oid)
    print(f"[S8] 已完成订单不可取消: {state} | API: {resp.json()}")
    test_results.append({"scenario": "已完成订单不可取消", "state": state, "api": resp.json()})

    # Summary
    print("\n" + "=" * 70)
    print("STATE MACHINE TEST SUMMARY")
    for r in test_results:
        print(f"  {r['scenario']}: {r['state']}")
    print("=" * 70)

    with open("tests/data/experiment_4_v3_results.json", "w") as f:
        json.dump(test_results, f, indent=2, ensure_ascii=False)

if __name__ == "__main__":
    main()
