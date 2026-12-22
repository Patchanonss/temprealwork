"""End-to-end verification for Phase 8: settlement-operations, fees, reserves, holds, governance, disputes, adjustments."""
import datetime
import json
import os
import unittest
import urllib.error
import urllib.request
import uuid

GATEWAY = os.getenv("GATEWAY_URL", "http://127.0.0.1:8083").rstrip("/")
SETTLEMENT_MS = os.getenv("SETTLEMENT_OPERATIONS_URL", "http://127.0.0.1:8087").rstrip("/")
OPS_SECRET = os.getenv("OPS_SECRET", "local-ops-secret")
INTERNAL_SECRET = os.getenv("INTERNAL_SECRET", "local-internal-secret")


def call(base, method, path, body=None, headers=None):
    hdrs = {"Accept": "application/json", **(headers or {})}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        hdrs["Content-Type"] = "application/json"
    req = urllib.request.Request(base + path, data=data, headers=hdrs, method=method)
    try:
        resp = urllib.request.urlopen(req, timeout=15)
    except urllib.error.HTTPError as err:
        resp = err
    with resp:
        raw = resp.read()
        return resp.status, json.loads(raw) if raw else None


def iso_hours(hours):
    return (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(hours=hours)).isoformat().replace("+00:00", "Z")


class Phase8SettlementOperationsTest(unittest.TestCase):
    def ops(self, token=None):
        return {"Authorization": "Bearer " + token} if token else {"X-Ops-Secret": OPS_SECRET}

    def create_operator(self, role="OPS_FINANCE"):
        email = f"{role.lower()}_{uuid.uuid4().hex[:8]}@meridian.test"
        pw = "SecurePass#2026"
        status, _ = call(GATEWAY, "POST", "/ops/v1/operators", {
            "email": email, "displayName": role, "role": role, "password": pw
        }, self.ops())
        self.assertEqual(status, 201)
        status, sess = call(GATEWAY, "POST", "/ops/v1/operators/sessions", {"email": email, "password": pw})
        self.assertEqual(status, 201)
        return sess["token"]

    def create_active_merchant(self):
        m = "p8_" + uuid.uuid4().hex[:10]
        status, _ = call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": m, "legalName": "Settlement Corp", "country": "US"
        }, self.ops())
        self.assertEqual(status, 201)
        call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/submit", {}, self.ops())
        call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/approve", {}, self.ops())
        _, key_body = call(GATEWAY, "POST", f"/ops/v1/merchants/{m}/api-keys", {
            "name": "admin", "role": "ADMIN"
        }, self.ops())
        return m, key_body["token"]

    def capture_via_gateway(self, merchant, token, amount=10000):
        status, p = call(GATEWAY, "POST", f"/v1/merchants/{merchant}/payments",
                         {"amountMinor": amount, "currency": "USD"},
                         {"Authorization": "Bearer " + token, "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 201, p)
        status, _ = call(GATEWAY, "POST", f"/v1/merchants/{merchant}/payments/{p['id']}/authorize",
                         {}, {"Authorization": "Bearer " + token, "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 200)
        status, cap = call(GATEWAY, "POST", f"/v1/merchants/{merchant}/payments/{p['id']}/capture",
                           {"amountMinor": amount},
                           {"Authorization": "Bearer " + token, "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 200, cap)
        return p["id"]

    def test_service_readiness_and_queues(self):
        status, body = call(SETTLEMENT_MS, "GET", "/ready")
        self.assertEqual(status, 200, body)
        status, q = call(SETTLEMENT_MS, "GET", "/internal/v1/health/queues")
        self.assertEqual(status, 200, q)
        self.assertIn("settlementOutboxPending", q["queues"])
        self.assertIn("migrations", q)

    def test_fees_rolling_reserves_manual_hold_and_extended_balance(self):
        merchant, tok = self.create_active_merchant()
        call(GATEWAY, "PUT", f"/ops/v1/merchants/{merchant}/fee-schedule", {
            "currency": "USD", "interchangeBps": 150, "processingBps": 50,
            "fixedFeeMinor": 25, "monthlyVolumeThresholdMinor": 0
        }, self.ops())
        call(GATEWAY, "PUT", f"/ops/v1/merchants/{merchant}/reserve-policy", {
            "currency": "USD", "reserveBps": 1000, "holdDays": 0, "enabled": True
        }, self.ops())

        pid = self.capture_via_gateway(merchant, tok, 10000)

        # Pre-settlement refund allocation shows full amount from pending.
        status, alloc = call(GATEWAY, "GET", f"/v1/merchants/{merchant}/payments/{pid}/refund-allocation",
                             headers={"Authorization": "Bearer " + tok})
        self.assertEqual(status, 200, alloc)
        self.assertFalse(alloc["settled"])
        self.assertEqual(alloc["fromPendingMinor"], 10000)

        status, batch = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/settlement-batches/run",
                             {"currency": "USD", "paymentIds": [pid]},
                             {**self.ops(), "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 201, batch)
        # fees = 150 + 50 + 25 = 225; afterFees = 9775; reserve 10% = 978; net = 8797
        self.assertEqual(batch["totalFeeMinor"], 225)
        self.assertEqual(batch["reserveMinor"], 978)
        self.assertEqual(batch["netAvailableMinor"], 8797)

        # Place and release a manual hold.
        status, hold = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/holds", {
            "currency": "USD", "amountMinor": 1000, "reason": "risk review"
        }, self.ops())
        self.assertEqual(status, 201, hold)

        status, bal = call(GATEWAY, "GET", f"/v1/merchants/{merchant}/balances/USD/extended",
                           headers={"Authorization": "Bearer " + tok})
        self.assertEqual(status, 200, bal)
        self.assertEqual(bal["availableMinor"], 7797)
        self.assertEqual(bal["reservedMinor"], 978)
        self.assertEqual(bal["heldMinor"], 1000)

        status, _ = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/holds/{hold['id']}/release",
                         {"reason": "cleared"}, self.ops())
        self.assertEqual(status, 200)
        status, released = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/reserves/release-due", {}, self.ops())
        self.assertEqual(status, 200, released)
        self.assertEqual(len(released), 1)

        status, bal_after = call(GATEWAY, "GET", f"/v1/merchants/{merchant}/balances/USD/extended",
                                 headers={"Authorization": "Bearer " + tok})
        self.assertEqual(bal_after["availableMinor"], 9775)
        self.assertEqual(bal_after["reservedMinor"], 0)
        self.assertEqual(bal_after["heldMinor"], 0)

    def test_payout_governance_auto_approve_and_four_eyes_audit(self):
        fin_a = self.create_operator("OPS_FINANCE")
        fin_b = self.create_operator("OPS_FINANCE")
        merchant, tok = self.create_active_merchant()
        pid = self.capture_via_gateway(merchant, tok, 20000)
        call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/settlement-batches/run",
             {"currency": "USD", "paymentIds": [pid]},
             {**self.ops(fin_a), "Idempotency-Key": uuid.uuid4().hex})
        call(GATEWAY, "PUT", f"/ops/v1/merchants/{merchant}/payout-policy", {
            "currency": "USD", "autoApproveThresholdMinor": 2000, "fourEyesThresholdMinor": 5000
        }, self.ops(fin_a))

        # Small payout auto-approves.
        status, small = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/payout-governance", {
            "beneficiaryRef": "acct-1", "currency": "USD", "amountMinor": 1500, "reason": "small"
        }, {**self.ops(fin_a), "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 201, small)
        self.assertEqual(small["status"], "APPROVED")
        self.assertTrue(small["autoApproved"])

        # Large payout requires 4-eyes approval.
        status, big = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/payout-governance", {
            "beneficiaryRef": "acct-1", "currency": "USD", "amountMinor": 8000, "reason": "large"
        }, {**self.ops(fin_a), "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 201, big)
        self.assertEqual(big["status"], "PENDING_APPROVAL")
        self.assertTrue(big["requiresFourEyes"])

        status, err = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/payout-governance/{big['id']}/approve",
                           {"reason": "self"}, self.ops(fin_a))
        self.assertEqual(status, 409, err)
        self.assertEqual(err["code"], "four_eyes_violation")

        status, approved = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/payout-governance/{big['id']}/approve",
                                {"reason": "verified"}, self.ops(fin_b))
        self.assertEqual(status, 200, approved)
        status, executed = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/payout-governance/{big['id']}/execute",
                                {}, self.ops(fin_b))
        self.assertEqual(status, 200, executed)
        self.assertEqual(executed["status"], "EXECUTED")

        status, audit = call(GATEWAY, "GET", f"/ops/v1/merchants/{merchant}/payout-governance/{big['id']}/audit",
                             headers=self.ops(fin_a))
        self.assertEqual(status, 200)
        self.assertEqual([a["action"] for a in audit], ["REQUESTED", "APPROVED", "EXECUTED"])

    def test_dispute_deadline_queue_and_adjustment_journal_workflow(self):
        fin_a = self.create_operator("OPS_FINANCE")
        fin_b = self.create_operator("OPS_FINANCE")
        merchant, tok = self.create_active_merchant()
        pid = self.capture_via_gateway(merchant, tok, 5000)

        status, dcase = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/dispute-cases", {
            "paymentId": pid, "providerReference": "cb-" + uuid.uuid4().hex[:8],
            "currency": "USD", "amountMinor": 2500, "reason": "fraud", "deadline": iso_hours(24)
        }, self.ops(fin_a))
        self.assertEqual(status, 201, dcase)

        status, queue = call(GATEWAY, "GET", "/ops/v1/disputes/deadline-queue?dueWithinHours=48&status=OPEN",
                             headers=self.ops(fin_a))
        self.assertEqual(status, 200)
        self.assertTrue(any(item["dispute"]["id"] == dcase["id"] for item in queue))

        # Representment fails before checklist completion.
        status, err = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/dispute-cases/{dcase['id']}/represent",
                           {}, self.ops(fin_a))
        self.assertEqual(status, 409, err)
        self.assertEqual(err["code"], "checklist_incomplete")

        for item_key in ("ORDER_INVOICE", "DELIVERY_PROOF", "CUSTOMER_COMMS"):
            status, _ = call(GATEWAY, "PATCH",
                             f"/ops/v1/merchants/{merchant}/dispute-cases/{dcase['id']}/checklist/{item_key}",
                             {"evidenceRef": "doc-" + item_key}, self.ops(fin_a))
            self.assertEqual(status, 200)
        status, represented = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/dispute-cases/{dcase['id']}/represent",
                                   {}, self.ops(fin_a))
        self.assertEqual(status, 200, represented)
        self.assertEqual(represented["status"], "REPRESENTED")

        # Reconciliation fee mismatch detail + 4-eyes compensating adjustment journal.
        status, exc = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/reconciliation-exceptions", {
            "runReference": "run-" + uuid.uuid4().hex[:6], "paymentReference": pid,
            "exceptionType": "FEE_MISMATCH", "currency": "USD",
            "expectedAmountMinor": 5000, "actualAmountMinor": 5000,
            "expectedFeeMinor": 100, "actualFeeMinor": 175, "notes": "Provider overcharged fee"
        }, self.ops(fin_a))
        self.assertEqual(status, 201, exc)
        self.assertEqual(exc["feeDeltaMinor"], 75)

        status, adj = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/adjustments", {
            "exceptionId": exc["id"], "currency": "USD",
            "debitAccount": "PROCESSING_FEE_REVENUE",
            "creditAccount": f"MERCHANT_AVAILABLE:{merchant}",
            "amountMinor": 75, "reason": "Rebate provider fee overcharge"
        }, self.ops(fin_a))
        self.assertEqual(status, 201, adj)

        status, self_err = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/adjustments/{adj['id']}/approve",
                                {"reason": "self"}, self.ops(fin_a))
        self.assertEqual(status, 409, self_err)
        self.assertEqual(self_err["code"], "four_eyes_violation")

        status, posted = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/adjustments/{adj['id']}/approve",
                              {"reason": "confirmed against invoice"}, self.ops(fin_b))
        self.assertEqual(status, 200, posted)
        self.assertEqual(posted["status"], "APPROVED")
        self.assertIsNotNone(posted["journalEntryId"])


if __name__ == "__main__":
    unittest.main()
