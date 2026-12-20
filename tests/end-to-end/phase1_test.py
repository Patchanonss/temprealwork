"""Black-box payment scenarios against a running Phase 1 stack."""
import concurrent.futures
import json
import os
import time
import unittest
import urllib.error
import urllib.request
import uuid

CORE_URL = os.environ.get("CORE_URL", "http://localhost:8080").rstrip("/")


def request(method, path, payload=None, key=None, extra_headers=None):
    headers = {"Accept": "application/json"}
    headers.update(extra_headers or {})
    data = None
    if payload is not None:
        data = json.dumps(payload).encode()
        headers["Content-Type"] = "application/json"
    if key is not None:
        headers["Idempotency-Key"] = key
    req = urllib.request.Request(CORE_URL + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        body = response.read()
        return response.status, json.loads(body) if body else None


class PaymentsTest(unittest.TestCase):
    def setUp(self):
        self.merchant = "merchant-" + uuid.uuid4().hex
        self.path = f"/v1/merchants/{self.merchant}/payments"

    def key(self):
        return uuid.uuid4().hex

    def create(self, scenario="APPROVE", key=None, amount=1000):
        key = key or self.key()
        payload = {"amountMinor": amount, "currency": "USD", "scenario": scenario}
        status, payment = request("POST", self.path, payload, key)
        self.assertEqual(status, 201, payment)
        self.assertEqual(payment["status"], "CREATED")
        self.assertEqual(payment["merchantId"], self.merchant)
        return payment, key, payload

    def action(self, payment, name, payload=None, key=None):
        return request("POST", f"{self.path}/{payment['id']}/{name}", payload or {}, key or self.key())

    def test_create_idempotency_and_isolation(self):
        payment, key, payload = self.create()
        status, replay = request("POST", self.path, payload, key)
        self.assertIn(status, (200, 201))
        self.assertEqual(replay["id"], payment["id"])
        status, _ = request("POST", self.path, {**payload, "amountMinor": 1001}, key)
        self.assertEqual(status, 409)
        status, _ = request("GET", f"/v1/merchants/other-{self.merchant}/payments/{payment['id']}")
        self.assertEqual(status, 404)

    def test_partial_capture_retry_and_balanced_journal(self):
        payment, _, _ = self.create()
        status, authorized = self.action(payment, "authorize")
        self.assertEqual(status, 200, authorized)
        self.assertEqual(authorized["status"], "AUTHORIZED")
        self.assertEqual(authorized["authorizedMinor"], 1000)
        key = self.key()
        status, captured = self.action(payment, "capture", {"amountMinor": 600}, key)
        self.assertEqual(status, 200, captured)
        self.assertEqual(captured["status"], "CAPTURED")
        self.assertEqual(captured["capturedMinor"], 600)
        status, replay = self.action(payment, "capture", {"amountMinor": 600}, key)
        self.assertEqual(status, 200, replay)
        self.assertEqual(replay["capturedMinor"], 600)
        status, entries = request("GET", f"{self.path}/{payment['id']}/journal")
        self.assertEqual(status, 200, entries)
        self.assertEqual(len(entries), 1)
        for entry in entries:
            self.assertEqual(entry["paymentId"], payment["id"])
            self.assertEqual(entry["currency"], "USD")
            totals = {side: sum(p["amountMinor"] for p in entry["postings"] if p["side"] == side) for side in ("DEBIT", "CREDIT")}
            self.assertEqual(totals, {"DEBIT": 600, "CREDIT": 600})

    def test_decline_and_cancel(self):
        payment, _, _ = self.create("DECLINE")
        status, declined = self.action(payment, "authorize")
        self.assertEqual(status, 200, declined)
        self.assertEqual(declined["status"], "DECLINED")
        payment, _, _ = self.create()
        status, canceled = self.action(payment, "cancel")
        self.assertEqual(status, 200, canceled)
        self.assertEqual(canceled["status"], "CANCELED")
        status, _ = self.action(payment, "authorize")
        self.assertEqual(status, 409)

    def test_timeout_retry_uses_same_command(self):
        payment, _, _ = self.create("TIMEOUT_ONCE")
        key = self.key()
        status, result = self.action(payment, "authorize", key=key)
        self.assertEqual(status, 503, result)
        status, result = self.action(payment, "authorize", key=key)
        self.assertEqual(status, 200, result)
        self.assertEqual(result["status"], "AUTHORIZED")

    def test_concurrent_capture_only_posts_once(self):
        payment, _, _ = self.create()
        status, _ = self.action(payment, "authorize")
        self.assertEqual(status, 200)
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(self.action, payment, "capture", {"amountMinor": 600}) for _ in range(2)]
            statuses = sorted(f.result()[0] for f in futures)
        self.assertEqual(statuses, [200, 409])
        status, entries = request("GET", f"{self.path}/{payment['id']}/journal")
        self.assertEqual(status, 200)
        self.assertEqual(len(entries), 1)

    def test_duplicate_callback_posts_only_once(self):
        payment, _, _ = self.create("DUPLICATE_CALLBACK")
        status, result = self.action(payment, "authorize")
        self.assertEqual(status, 200, result)
        status, result = self.action(payment, "capture", {"amountMinor": 600})
        self.assertEqual(status, 200, result)
        status, entries = request("GET", f"{self.path}/{payment['id']}/journal")
        self.assertEqual(status, 200, entries)
        self.assertEqual(len(entries), 1)

    def test_cancel_authorized_payment(self):
        payment, _, _ = self.create()
        status, result = self.action(payment, "authorize")
        self.assertEqual(status, 200, result)
        status, result = self.action(payment, "cancel")
        self.assertEqual(status, 200, result)
        self.assertEqual(result["status"], "CANCELED")

    def test_concurrent_same_key_capture_replays(self):
        payment, _, _ = self.create()
        status, result = self.action(payment, "authorize")
        self.assertEqual(status, 200, result)
        key = self.key()
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(self.action, payment, "capture", {"amountMinor": 600}, key) for _ in range(2)]
            results = [f.result() for f in futures]
        self.assertEqual([result[0] for result in results], [200, 200], results)
        self.assertEqual([result[1]["capturedMinor"] for result in results], [600, 600])
        status, entries = request("GET", f"{self.path}/{payment['id']}/journal")
        self.assertEqual(status, 200, entries)
        self.assertEqual(len(entries), 1)

    def test_invalid_amounts_and_key_reuse(self):
        status, _ = request("POST", self.path, {"amountMinor": 0, "currency": "USD", "scenario": "APPROVE"}, self.key())
        self.assertEqual(status, 400)
        payment, key, _ = self.create()
        status, _ = self.action(payment, "authorize", key=key)
        self.assertEqual(status, 409)
        status, result = self.action(payment, "authorize")
        self.assertEqual(status, 200, result)
        status, _ = self.action(payment, "capture", {"amountMinor": 1001})
        self.assertEqual(status, 400)
        status, _ = self.action(payment, "capture", {"amountMinor": 0})
        self.assertEqual(status, 400)

    def test_create_replay_preserves_original_response(self):
        payment, key, payload = self.create()
        status, result = self.action(payment, "authorize")
        self.assertEqual(status, 200, result)
        status, result = self.action(payment, "capture", {"amountMinor": 600})
        self.assertEqual(status, 200, result)
        status, replay = request("POST", self.path, payload, key)
        self.assertIn(status, (200, 201))
        self.assertEqual(replay["status"], "CREATED")
        self.assertEqual(replay["capturedMinor"], 0)

    def test_recovery_completes_abandoned_command(self):
        payment, _, _ = self.create("TIMEOUT_ONCE")
        status, result = self.action(payment, "authorize")
        self.assertEqual(status, 503, result)
        deadline = time.monotonic() + 50
        while time.monotonic() < deadline:
            status, result = request("GET", f"{self.path}/{payment['id']}")
            self.assertEqual(status, 200, result)
            if result["status"] == "AUTHORIZED":
                self.assertEqual(result["authorizedMinor"], 1000)
                return
            time.sleep(1)
        self.fail("Recovery did not resolve the abandoned provider command")

    def test_fractional_minor_units_are_rejected(self):
        for amount in (10.5, "100"):
            status, result = request("POST", self.path, {"amountMinor": amount, "currency": "USD"}, self.key())
            self.assertEqual(status, 400, result)

    def test_callback_rejects_invalid_secret(self):
        status, _ = request("POST", "/internal/v1/provider-callbacks", {}, extra_headers={"X-Provider-Secret": "invalid"})
        self.assertEqual(status, 401)


if __name__ == "__main__":
    unittest.main()
