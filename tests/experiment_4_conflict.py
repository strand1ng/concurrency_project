#!/usr/bin/env python3
"""
Experiment 4: Concurrent Order Conflict - Optimistic Lock Test
- Same order: simultaneous cancel AND pay-success
- Tests: optimistic lock retry rate, failure rate, DB connection pool
"""
import requests
import time
import json
import subprocess
import csv
import threading
from concurrent.futures import ThreadPoolExecutor, as_completed

BASE_URL = "http://localhost:8081"
MYSQL = "/opt/homebrew/opt/mysql@8.4/bin/mysql -u root -p1 hmdp"

def get_token():
    with open("tests/data/tokens.csv") as f:
        reader = csv.DictReader(f)
        for row in reader:
            return row["token"]

def get_order_ids():
    """Get existing order IDs for testing"""
    result = subprocess.run(
        [*MYSQL.split(), "-N", "-e", "SELECT id FROM tb_voucher_order WHERE order_status=1 AND pay_status=1 ORDER BY id DESC LIMIT 10"],
        capture_output=True, text=True
    )
    return [x.strip() for x in result.stdout.strip().split("\n") if x.strip()]

def run_experiment_4():
    print("=" * 70)
    print("EXPERIMENT 4: Concurrent Order Conflict - Optimistic Lock Test")
    print("=" * 70)

    token = get_token()
    headers = {"authorization": token, "Content-Type": "application/json"}
    order_ids = get_order_ids()

    if not order_ids:
        print("  No test orders found! Run experiment 1 first to create orders.")
        return

    print(f"  Test orders: {order_ids[:5]}...")

    all_results = []
    for order_id in order_ids[:5]:
        print(f"\n  --- Testing Order {order_id} ---")

        # Reset order status first
        subprocess.run(
            [*MYSQL.split(), "-e",
             f"UPDATE tb_voucher_order SET order_status=1, pay_status=1, version=0 WHERE id={order_id}"],
            capture_output=True
        )

        # Concurrent cancel + pay-success
        def cancel_order():
            try:
                start = time.perf_counter()
                resp = requests.post(f"{BASE_URL}/voucher-order/cancel/{order_id}",
                                   headers=headers, timeout=10)
                lat = (time.perf_counter() - start) * 1000
                return "cancel", lat, resp.json()
            except Exception as e:
                return "cancel", 0, str(e)

        def pay_success():
            try:
                start = time.perf_counter()
                resp = requests.post(f"{BASE_URL}/voucher-order/pay-success/{order_id}",
                                   headers=headers, timeout=10)
                lat = (time.perf_counter() - start) * 1000
                return "pay", lat, resp.json()
            except Exception as e:
                return "pay", 0, str(e)

        # Run both concurrently using threads started at the same time
        results = {}
        barrier = threading.Barrier(2, timeout=5)

        def worker(action):
            barrier.wait()  # Synchronize start
            tag, lat, data = action()
            results[tag] = {"latency_ms": lat, "data": data}

        t1 = threading.Thread(target=worker, args=(cancel_order,))
        t2 = threading.Thread(target=worker, args=(pay_success,))

        t1.start()
        t2.start()
        t1.join(timeout=10)
        t2.join(timeout=10)

        # Check final state
        final_order_status = subprocess.run(
            [*MYSQL.split(), "-N", "-e", f"SELECT order_status FROM tb_voucher_order WHERE id={order_id}"],
            capture_output=True, text=True
        ).stdout.strip()
        final_pay_status = subprocess.run(
            [*MYSQL.split(), "-N", "-e", f"SELECT pay_status FROM tb_voucher_order WHERE id={order_id}"],
            capture_output=True, text=True
        ).stdout.strip()
        final_version = subprocess.run(
            [*MYSQL.split(), "-N", "-e", f"SELECT version FROM tb_voucher_order WHERE id={order_id}"],
            capture_output=True, text=True
        ).stdout.strip()

        print(f"    Cancel result: {results.get('cancel', {}).get('data')}")
        print(f"    Pay result: {results.get('pay', {}).get('data')}")
        print(f"    Final DB: order_status={final_order_status}, pay_status={final_pay_status}, version={final_version}")

        all_results.append({
            "order_id": order_id,
            "cancel": results.get("cancel", {}),
            "pay": results.get("pay", {}),
            "final_order_status": final_order_status,
            "final_pay_status": final_pay_status,
            "final_version": final_version,
        })

    # Now test with high concurrency on a single order
    print(f"\n  --- High Concurrency Conflict Test (100 concurrent pairs) ---")
    test_order = order_ids[0]

    # Reset
    subprocess.run(
        [*MYSQL.split(), "-e", f"UPDATE tb_voucher_order SET order_status=1, pay_status=1, version=0 WHERE id={test_order}"],
        capture_output=True
    )

    conflict_results = {"cancel_success": 0, "cancel_fail": 0, "pay_success": 0, "pay_fail": 0}

    def concurrent_pair(_):
        # Start cancel and pay at same time
        latencies = {}
        responses = {}
        barrier = threading.Barrier(2, timeout=5)

        def do_cancel():
            try:
                barrier.wait()
                start = time.perf_counter()
                resp = requests.post(f"{BASE_URL}/voucher-order/cancel/{test_order}",
                                   headers=headers, timeout=10)
                latencies["cancel"] = (time.perf_counter() - start) * 1000
                responses["cancel"] = resp.json()
            except: pass

        def do_pay():
            try:
                barrier.wait()
                start = time.perf_counter()
                resp = requests.post(f"{BASE_URL}/voucher-order/pay-success/{test_order}",
                                   headers=headers, timeout=10)
                latencies["pay"] = (time.perf_counter() - start) * 1000
                responses["pay"] = resp.json()
            except: pass

        t1 = threading.Thread(target=do_cancel)
        t2 = threading.Thread(target=do_pay)
        t1.start(); t2.start()
        t1.join(timeout=10); t2.join(timeout=10)

        return responses, latencies

    with ThreadPoolExecutor(max_workers=50) as executor:
        futures = [executor.submit(concurrent_pair, i) for i in range(50)]
        for future in as_completed(futures):
            try:
                responses, latencies = future.result()
                cancel_data = responses.get("cancel", {})
                pay_data = responses.get("pay", {})
                if cancel_data.get("success"):
                    conflict_results["cancel_success"] += 1
                else:
                    conflict_results["cancel_fail"] += 1
                if pay_data.get("success"):
                    conflict_results["pay_success"] += 1
                else:
                    conflict_results["pay_fail"] += 1
            except:
                pass

    total = sum(conflict_results.values())
    print(f"    Total operations: {total}")
    for k, v in conflict_results.items():
        print(f"    {k}: {v} ({v/total*100:.1f}%)" if total > 0 else f"    {k}: {v}")

    # Save
    all_results.append({"conflict_stress_test": conflict_results})
    with open("tests/data/experiment_4_results.json", "w") as f:
        json.dump(all_results, f, indent=2, ensure_ascii=False, default=str)
    print(f"\n  Results saved to tests/data/experiment_4_results.json")

if __name__ == "__main__":
    run_experiment_4()
