"""End-to-end verification for Phase 9: payment core depth (multi-capture, auth expiry,
reversals, 3DS/SCA, search/cursor pagination, rule-based routing failover & audit history, /v2/ APIs)
and Go service hardening (WALLET_SIMULATOR, fault injection, /ready, async exports, webhook filtering,
email simulator, rate-limit headers, and SPA fallback)."""
import datetime
import json
import os
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
import uuid

GATEWAY = os.getenv("GATEWAY_URL", "http://127.0.0.1:8083").rstrip("/")
PROVIDER = os.getenv("PROVIDER_URL", "http://127.0.0.1:8081").rstrip("/")
NOTIFICATION = os.getenv("NOTIFICATION_URL", "http://127.0.0.1:8084").rstrip("/")
OPS_SECRET = os.getenv("OPS_SECRET", "local-ops-secret")
PROVIDER_SECRET = os.getenv("PROVIDER_SECRET", "local-simulation-secret")
NOTIFICATION_SECRET = os.getenv("NOTIFICATION_SECRET", "local-notification-secret")


def call_raw(base, method, path, body=None, headers=None):
    hdrs = {**(headers or {})}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        hdrs.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(base + path, data=data, headers=hdrs, method=method)
    try:
        resp = urllib.request.urlopen(req, timeout=15)
    except urllib.error.HTTPError as err:
        resp = err
    with resp:
        return resp.status, dict(resp.headers), resp.read()


def call(base, method, path, body=None, headers=None):
    hdrs = {"Accept": "application/json", **(headers or {})}
    status, _, raw = call_raw(base, method, path, body, hdrs)
    return status, json.loads(raw) if raw else None


def iso_offset(seconds=0):
    return (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(seconds=seconds)).isoformat().replace("+00:00", "Z")


class Phase9Test(unittest.TestCase):
    def ops(self):
        return {"X-Ops-Secret": OPS_SECRET}

    def auth(self, token, idem=None):
        h = {"Authorization": "Bearer " + token}
        if idem is not None:
            h["Idempotency-Key"] = idem
        return h

    def create_active_merchant(self):
        m = "p9_" + uuid.uuid4().hex[:10]
        status, _ = call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": m, "legalName": "Phase 9 Corp", "country": "US"
        }, self.ops())
        self.assertEqual(status, 201)
        call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/submit", {}, self.ops())
        call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/approve", {}, self.ops())
        _, key_body = call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/api-keys", {
            "name": "admin", "role": "ADMIN"
        }, self.ops())
        return m, key_body["token"]

    def test_v2_multi_capture_and_reversal(self):
        m, tok = self.create_active_merchant()
        status, p = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
            "amountMinor": 1000, "currency": "USD", "captureMode": "MULTIPLE"
        }, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 201, p)
        pid = p["id"]

        status, auth = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/authorize",
                            {}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, auth)
        self.assertEqual(auth["status"], "AUTHORIZED")
        self.assertEqual(auth["remainingCapturableMinor"], 1000)

        # First partial capture (400)
        status, cap1 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/capture",
                            {"amountMinor": 400, "finalCapture": False}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, cap1)
        self.assertEqual(cap1["status"], "PARTIALLY_CAPTURED")
        self.assertEqual(cap1["capturedMinor"], 400)
        self.assertEqual(cap1["remainingCapturableMinor"], 600)
        self.assertEqual(len(cap1["captures"]), 1)

        # Second partial capture (300) with finalCapture=true
        status, cap2 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/capture",
                            {"amountMinor": 300, "finalCapture": True}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, cap2)
        self.assertEqual(cap2["status"], "CAPTURED")
        self.assertEqual(cap2["capturedMinor"], 700)
        self.assertEqual(cap2["remainingCapturableMinor"], 0)
        self.assertEqual(len(cap2["captures"]), 2)

        # Reverse captured payment
        status, rev = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/reverse",
                           {}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, rev)
        self.assertEqual(rev["status"], "REVERSED")
        self.assertEqual(rev["reversedMinor"], 700)

        status, journal = call(GATEWAY, "GET", f"/v2/merchants/{m}/payments/{pid}/journal",
                               headers=self.auth(tok))
        self.assertEqual(status, 200)
        self.assertEqual(len(journal), 3)  # 2 captures + 1 compensating reversal

    def test_v2_sca_challenge_approve_and_fail(self):
        m, tok = self.create_active_merchant()
        # SCA approved flow
        status, p = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
            "amountMinor": 1500, "currency": "USD", "scaRequired": True
        }, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 201, p)
        pid = p["id"]
        status, auth = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/authorize",
                            {}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, auth)
        self.assertEqual(auth["status"], "REQUIRES_ACTION")
        self.assertIsNotNone(auth["scaChallenge"])
        self.assertEqual(auth["scaChallenge"]["status"], "PENDING")

        status, done = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/sca/complete",
                            {"outcome": "APPROVED"}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, done)
        self.assertEqual(done["status"], "AUTHORIZED")
        self.assertEqual(done["scaChallenge"]["status"], "APPROVED")

        # SCA failed flow
        status, p2 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
            "amountMinor": 1500, "currency": "USD", "scenario": "SCA_CHALLENGE"
        }, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 201, p2)
        call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{p2['id']}/authorize",
             {}, self.auth(tok, uuid.uuid4().hex))
        status, failed = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{p2['id']}/sca/complete",
                              {"outcome": "FAILED"}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, failed)
        self.assertEqual(failed["status"], "DECLINED")
        self.assertEqual(failed["scaChallenge"]["status"], "FAILED")

    def test_authorization_expiry_and_capture_guard(self):
        m, tok = self.create_active_merchant()
        status, p = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
            "amountMinor": 900, "currency": "USD", "authExpiresInSeconds": 1
        }, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 201, p)
        pid = p["id"]
        status, auth = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/authorize",
                            {}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 200, auth)
        time.sleep(1.5)

        # Capture after expiry must fail with 409 authorization_expired
        status, err = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{pid}/capture",
                           {"amountMinor": 900}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 409, err)
        self.assertEqual(err["code"], "authorization_expired")

        # Sweep marks payment EXPIRED
        status, sweep = call(GATEWAY, "POST", "/ops/v1/payments/expire-stale?limit=100", {}, self.ops())
        self.assertEqual(status, 200, sweep)
        status, after = call(GATEWAY, "GET", f"/v2/merchants/{m}/payments/{pid}", headers=self.auth(tok))
        self.assertEqual(status, 200)
        self.assertEqual(after["status"], "EXPIRED")

    def test_bounded_search_and_cursor_pagination(self):
        m, tok = self.create_active_merchant()
        start = iso_offset(-60)
        created_ids = []
        for amt in (100, 200, 300):
            status, p = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
                "amountMinor": amt, "currency": "USD"
            }, self.auth(tok, uuid.uuid4().hex))
            self.assertEqual(status, 201)
            created_ids.append(p["id"])
        end = iso_offset(60)

        qs = urllib.parse.urlencode({"from": start, "to": end, "limit": 2})
        status, page1 = call(GATEWAY, "GET", f"/v2/merchants/{m}/payments?{qs}", headers=self.auth(tok))
        self.assertEqual(status, 200, page1)
        self.assertEqual(len(page1["items"]), 2)
        self.assertTrue(page1["hasMore"])
        self.assertIsNotNone(page1["nextCursor"])

        qs2 = urllib.parse.urlencode({"from": start, "to": end, "limit": 2, "cursor": page1["nextCursor"]})
        status, page2 = call(GATEWAY, "GET", f"/v2/merchants/{m}/payments?{qs2}", headers=self.auth(tok))
        self.assertEqual(status, 200, page2)
        self.assertEqual(len(page2["items"]), 1)
        self.assertFalse(page2["hasMore"])

        seen = {item["id"] for item in page1["items"] + page2["items"]}
        self.assertEqual(seen, set(created_ids))

        # Invalid range rejected
        bad_qs = urllib.parse.urlencode({"from": end, "to": start})
        status, _ = call(GATEWAY, "GET", f"/v2/merchants/{m}/payments?{bad_qs}", headers=self.auth(tok))
        self.assertEqual(status, 400)

    def test_routing_rules_wallet_adapter_failover_and_audit_history(self):
        status, ready = call(PROVIDER, "GET", "/ready")
        self.assertEqual(status, 200, ready)

        m, tok = self.create_active_merchant()
        status, rule = call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/provider-routing-rules", {
            "currency": "USD", "priority": 10, "minAmountMinor": 0,
            "primaryProvider": "WALLET_SIMULATOR", "fallbackProvider": "CARD_SIMULATOR"
        }, self.ops())
        self.assertEqual(status, 201, rule)

        # Inject 1 fault on WALLET_SIMULATOR so authorization fails over to CARD_SIMULATOR
        status, _ = call(PROVIDER, "POST", "/internal/v1/faults", {
            "provider": "WALLET_SIMULATOR", "httpStatus": 503, "remaining": 1
        }, {"X-Provider-Secret": PROVIDER_SECRET})
        self.assertEqual(status, 200)

        try:
            status, p1 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
                "amountMinor": 500, "currency": "USD"
            }, self.auth(tok, uuid.uuid4().hex))
            self.assertEqual(status, 201)
            status, auth1 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{p1['id']}/authorize",
                                 {}, self.auth(tok, uuid.uuid4().hex))
            self.assertEqual(status, 200, auth1)
            self.assertEqual(auth1["status"], "AUTHORIZED")

            status, assign1 = call(GATEWAY, "GET", f"/v1/merchants/{m}/payments/{p1['id']}/provider",
                                   headers=self.auth(tok))
            self.assertEqual(status, 200)
            self.assertEqual(assign1["provider"], "CARD_SIMULATOR")

            # Next payment uses healthy WALLET_SIMULATOR directly
            status, p2 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments", {
                "amountMinor": 600, "currency": "USD"
            }, self.auth(tok, uuid.uuid4().hex))
            self.assertEqual(status, 201)
            status, auth2 = call(GATEWAY, "POST", f"/v2/merchants/{m}/payments/{p2['id']}/authorize",
                                 {}, self.auth(tok, uuid.uuid4().hex))
            self.assertEqual(status, 200, auth2)
            status, assign2 = call(GATEWAY, "GET", f"/v1/merchants/{m}/payments/{p2['id']}/provider",
                                   headers=self.auth(tok))
            self.assertEqual(status, 200)
            self.assertEqual(assign2["provider"], "WALLET_SIMULATOR")

            # Audit history contains RULE_CREATED and FAILOVER_APPLIED
            status, history = call(GATEWAY, "GET", f"/ops/v1/merchants/{m}/provider-routes/history?currency=USD",
                                   headers=self.ops())
            self.assertEqual(status, 200, history)
            actions = {entry["action"] for entry in history}
            self.assertIn("RULE_CREATED", actions)
            self.assertIn("FAILOVER_APPLIED", actions)
        finally:
            call(PROVIDER, "DELETE", "/internal/v1/faults", headers={"X-Provider-Secret": PROVIDER_SECRET})

    def test_reporting_async_exports_activity_summary_email_and_gateway_hardening(self):
        m, tok = self.create_active_merchant()
        start = iso_offset(-120)
        status, p = call(GATEWAY, "POST", f"/v1/merchants/{m}/payments",
                         {"amountMinor": 2500, "currency": "USD"}, self.auth(tok, uuid.uuid4().hex))
        self.assertEqual(status, 201)
        call(GATEWAY, "POST", f"/v1/merchants/{m}/payments/{p['id']}/authorize",
             {}, self.auth(tok, uuid.uuid4().hex))
        call(GATEWAY, "POST", f"/v1/merchants/{m}/payments/{p['id']}/capture",
             {"amountMinor": 2500}, self.auth(tok, uuid.uuid4().hex))
        end = iso_offset(120)

        # Async export job
        status, job = call(GATEWAY, "POST", f"/v1/merchants/{m}/reports/exports", {
            "currency": "USD", "from": start, "to": end
        }, self.auth(tok))
        self.assertEqual(status, 202, job)
        job_id = job["jobId"]

        for _ in range(30):
            status, current = call(GATEWAY, "GET", f"/v1/merchants/{m}/reports/exports/{job_id}",
                                   headers=self.auth(tok))
            self.assertEqual(status, 200)
            if current["status"] == "COMPLETED":
                break
            time.sleep(0.2)
        self.assertEqual(current["status"], "COMPLETED", current)
        self.assertGreaterEqual(current["rowCount"], 1)

        status, _, csv_bytes = call_raw(GATEWAY, "GET", f"/v1/merchants/{m}/reports/exports/{job_id}/download",
                                        headers=self.auth(tok))
        self.assertEqual(status, 200)
        self.assertIn(b"CAPTURE", csv_bytes)

        # Activity summary endpoint
        status, hdrs, raw_sum = call_raw(GATEWAY, "GET", f"/v1/merchants/{m}/reports/activity-summary",
                                         headers=self.auth(tok))
        self.assertEqual(status, 200, raw_sum)
        # Rate-limit headers present from merchant-gateway
        lower_hdrs = {k.lower(): v for k, v in hdrs.items()}
        self.assertIn("x-ratelimit-limit", lower_hdrs)
        self.assertIn("x-ratelimit-remaining", lower_hdrs)

        # Simulated email endpoint
        status, sent = call(NOTIFICATION, "POST", "/internal/v1/email/send", {
            "eventId": uuid.uuid4().hex, "merchantId": m, "recipient": f"ops+{m}@meridian.local",
            "subject": "Phase 9 test", "body": "hello"
        }, {"X-Notification-Secret": NOTIFICATION_SECRET})
        self.assertEqual(status, 201, sent)
        status, inbox = call(NOTIFICATION, "GET", f"/simulator/emails?merchantId={m}",
                             headers={"X-Notification-Secret": NOTIFICATION_SECRET})
        self.assertEqual(status, 200)
        self.assertGreaterEqual(len(inbox), 1)

        # SPA history fallback on merchant-gateway
        status, _, html = call_raw(GATEWAY, "GET", "/merchant/payments/deep-link-test")
        self.assertEqual(status, 200)
        self.assertIn(b"<!doctype html>", html.lower())


if __name__ == "__main__":
    unittest.main()
