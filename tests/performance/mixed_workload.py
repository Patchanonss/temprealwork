#!/usr/bin/env python3
"""Mixed-workload concurrent load and ledger-invariant verification suite."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import math
import os
import random
import time
import urllib.error
import urllib.request
import uuid


class GatewayClient:
    def __init__(self, base):
        self.base = base.rstrip("/")
        self.ops = {"X-Ops-Secret": os.getenv("OPS_SECRET", "local-ops-secret")}

    def call(self, method, path, expected, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(
            self.base + path,
            data=data,
            method=method,
            headers={"Content-Type": "application/json", **(headers or {})},
        )
        try:
            resp = urllib.request.urlopen(req, timeout=25)
        except urllib.error.HTTPError as err:
            resp = err
        with resp:
            if resp.status != expected:
                body_text = resp.read().decode("utf-8", errors="replace")
                raise RuntimeError(
                    f"{method} {path} returned {resp.status}, expected {expected}: {body_text[:200]}"
                )
            raw = resp.read()
            return json.loads(raw) if raw else None

    def create_merchant(self, merchant_id):
        path = "/ops/v1/merchants"
        self.call(
            "POST",
            path,
            201,
            {"merchantId": merchant_id, "legalName": "Perf Mixed Merchant", "country": "US"},
            self.ops,
        )
        for action in ("submit", "approve"):
            self.call("POST", f"{path}/{merchant_id}/{action}", 200, {}, self.ops)
        issued = self.call(
            "POST",
            f"{path}/{merchant_id}/api-keys",
            201,
            {"name": "perf", "role": "ADMIN"},
            self.ops,
        )
        return {"Authorization": "Bearer " + issued["token"]}


def assert_balanced_journals(client, merchant, auth, payment_id):
    journals = client.call("GET", f"/v1/merchants/{merchant}/payments/{payment_id}/journal", 200, headers=auth)
    if not journals:
        raise RuntimeError(f"Payment {payment_id} has no journal entries")
    for entry in journals:
        postings = entry.get("postings") or entry.get("lines") or []
        debits = sum(p["amountMinor"] for p in postings if (p.get("side") or p.get("direction")) == "DEBIT")
        credits = sum(p["amountMinor"] for p in postings if (p.get("side") or p.get("direction")) == "CREDIT")
        if debits != credits or debits <= 0:
            raise RuntimeError(
                f"Unbalanced journal {entry['id']} on payment {payment_id}: debits={debits} credits={credits}"
            )


def run_mixed_job(client, merchant, auth, prefix, index, amount, kind):
    start = time.monotonic()
    v1_path = f"/v1/merchants/{merchant}/payments"
    v2_path = f"/v2/merchants/{merchant}/payments"

    def cmd(suffix, target, expected, payload):
        return client.call(
            "POST",
            target,
            expected,
            payload,
            {**auth, "Idempotency-Key": f"{prefix}-{index}-{suffix}"},
        )

    if kind == "v1_capture_refund":
        created = cmd("c", v1_path, 201, {"amountMinor": amount, "currency": "USD", "scenario": "APPROVE"})
        pid = created["id"]
        cmd("a", f"{v1_path}/{pid}/authorize", 200, {})
        cmd("cap", f"{v1_path}/{pid}/capture", 200, {"amountMinor": amount})
        refund_amt = max(1, amount // 4)
        cmd("ref", f"{v1_path}/{pid}/refunds", 200, {"amountMinor": refund_amt})
        net_pending = amount - refund_amt
    elif kind == "v2_multi_capture":
        created = cmd(
            "c",
            v2_path,
            201,
            {"amountMinor": amount, "currency": "USD", "scenario": "APPROVE", "captureMode": "MULTIPLE"},
        )
        pid = created["id"]
        cmd("a", f"{v2_path}/{pid}/authorize", 200, {})
        first = amount // 2
        second = amount - first
        cmd("cap1", f"{v2_path}/{pid}/capture", 200, {"amountMinor": first, "finalCapture": False})
        cmd("cap2", f"{v2_path}/{pid}/capture", 200, {"amountMinor": second, "finalCapture": True})
        net_pending = amount
    elif kind == "v2_reverse":
        created = cmd("c", v2_path, 201, {"amountMinor": amount, "currency": "USD", "scenario": "APPROVE"})
        pid = created["id"]
        cmd("a", f"{v2_path}/{pid}/authorize", 200, {})
        cmd("rev", f"{v2_path}/{pid}/reverse", 200, {})
        net_pending = 0
    else:
        created = cmd("c", v1_path, 201, {"amountMinor": amount, "currency": "USD", "scenario": "APPROVE"})
        pid = created["id"]
        cmd("a", f"{v1_path}/{pid}/authorize", 200, {})
        cmd("cap", f"{v1_path}/{pid}/capture", 200, {"amountMinor": amount})
        # Also exercise read path under load
        client.call("GET", f"/v1/merchants/{merchant}/balances/USD", 200, headers=auth)
        net_pending = amount

    latency_ms = (time.monotonic() - start) * 1000
    return {
        "merchant": merchant,
        "paymentId": pid,
        "kind": kind,
        "netPendingMinor": net_pending,
        "latencyMs": latency_ms,
    }


def percentile(values, pct):
    ordered = sorted(values)
    idx = max(0, min(len(ordered) - 1, math.ceil(len(ordered) * pct) - 1))
    return round(ordered[idx], 2)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gateway", default=os.getenv("GATEWAY_URL", "http://127.0.0.1:8083"))
    parser.add_argument("--merchants", type=int, default=3)
    parser.add_argument("--operations", type=int, default=24)
    parser.add_argument("--workers", type=int, default=4)
    parser.add_argument("--seed", type=int, default=10)
    parser.add_argument("--max-p95-ms", type=int, default=0)
    args = parser.parse_args()

    client = GatewayClient(args.gateway)
    prefix = "perf_" + uuid.uuid4().hex[:10]
    merchants = [f"{prefix}_{i}" for i in range(args.merchants)]
    creds = {m: client.create_merchant(m) for m in merchants}

    rng = random.Random(args.seed)
    kinds = ("v1_capture", "v1_capture_refund", "v2_multi_capture", "v2_reverse")
    jobs = [
        (merchants[i % len(merchants)], i, rng.randint(200, 10000), kinds[i % len(kinds)])
        for i in range(args.operations)
    ]

    started = time.monotonic()
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        results = [
            f.result()
            for f in [
                pool.submit(run_mixed_job, client, m, creds[m], prefix, idx, amt, kind)
                for m, idx, amt, kind in jobs
            ]
        ]
    elapsed = time.monotonic() - started

    # Ledger invariant verification: balanced journals + exact balance reconciliation
    expected_pending = dict.fromkeys(merchants, 0)
    for r in results:
        expected_pending[r["merchant"]] += r["netPendingMinor"]
        if r["netPendingMinor"] > 0:
            assert_balanced_journals(client, r["merchant"], creds[r["merchant"]], r["paymentId"])

    for m, exp in expected_pending.items():
        bal = client.call("GET", f"/v1/merchants/{m}/balances/USD", 200, headers=creds[m])
        if bal["pendingMinor"] != exp or bal["availableMinor"] < 0:
            raise RuntimeError(
                f"Balance invariant failed for {m}: expected pending={exp}, got {bal}"
            )

    latencies = [r["latencyMs"] for r in results]
    summary = {
        "run": prefix,
        "merchants": len(merchants),
        "workflows": len(results),
        "p50Ms": percentile(latencies, 0.50),
        "p95Ms": percentile(latencies, 0.95),
        "p99Ms": percentile(latencies, 0.99),
        "workflowsPerSecond": round(len(results) / elapsed, 2),
        "ledgerInvariantsVerified": True,
    }
    print(json.dumps(summary, indent=2))
    if args.max_p95_ms and summary["p95Ms"] > args.max_p95_ms:
        raise SystemExit(f"p95 latency {summary['p95Ms']}ms exceeded budget {args.max_p95_ms}ms")


if __name__ == "__main__":
    main()
