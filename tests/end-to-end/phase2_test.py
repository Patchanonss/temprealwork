"""Black-box tests for merchant onboarding and money movement."""
import concurrent.futures
import json
import os
import unittest
import urllib.error
import urllib.request
import uuid

BASE = os.getenv("GATEWAY_URL", "http://127.0.0.1:8083").rstrip("/")
OPS_SECRET = os.getenv("OPS_SECRET", "local-ops-secret")


def call(method, path, body=None, token=None, key=None, ops=False):
    headers = {"Accept": "application/json"}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    if key:
        headers["Idempotency-Key"] = key
    if ops:
        headers["X-Ops-Secret"] = OPS_SECRET
    request = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        data = response.read()
        return response.status, json.loads(data) if data else None


def key():
    return uuid.uuid4().hex


class MoneyMovementTest(unittest.TestCase):
    def expect(self, status, result, expected):
        self.assertEqual(status, expected, result)
        return result

    def setUp(self):
        self.merchant = "m_" + uuid.uuid4().hex
        self.ops = "/ops/v1/merchants/" + self.merchant
        self.base = "/v1/merchants/" + self.merchant
        merchant = self.expect(*call("POST", "/ops/v1/merchants", {"merchantId": self.merchant,
            "legalName": "Test Merchant", "country": "US"}, ops=True), 201)
        self.assertEqual(merchant["status"], "DRAFT")
        for action, state in (("submit", "SUBMITTED"), ("approve", "ACTIVE")):
            result = self.expect(*call("POST", self.ops + "/" + action, {}, ops=True), 200)
            self.assertEqual(result["status"], state)
        self.token = self.create_key("ADMIN")

    def create_key(self, role):
        result = self.expect(*call("POST", self.ops + "/api-keys", {"name": role, "role": role}, ops=True), 201)
        return result["token"]

    def capture(self, amount=1000):
        path = self.base + "/payments"
        payment = self.expect(*call("POST", path, {"amountMinor": amount, "currency": "USD", "scenario": "APPROVE"}, self.token, key()), 201)
        path += "/" + payment["id"]
        self.expect(*call("POST", path + "/authorize", {}, self.token, key()), 200)
        self.expect(*call("POST", path + "/capture", {"amountMinor": amount}, self.token, key()), 200)
        return payment["id"]

    def balance(self):
        return self.expect(*call("GET", self.base + "/balances/USD", token=self.token), 200)

    def beneficiary(self):
        return self.expect(*call("POST", self.base + "/beneficiaries", {"name": "Primary", "bankReference": "test-bank", "currency": "USD"}, self.token, key()), 201)

    def settle(self, payment_id, fee=0, request_key=None):
        return call("POST", self.ops + "/settlements", {"currency": "USD", "paymentIds": [payment_id], "feeMinor": fee}, key=request_key or key(), ops=True)

    def refund(self, payment_id, amount, request_key=None):
        return call("POST", self.base + "/payments/" + payment_id + "/refunds", {"amountMinor": amount, "scenario": "APPROVE"}, self.token, request_key or key())

    def test_onboarding_access_and_tenant_isolation(self):
        reader = self.create_key("READ_ONLY")
        status, _ = call("POST", self.base + "/payments", {"amountMinor": 100, "currency": "USD"}, reader, key())
        self.assertEqual(status, 403)
        status, _ = call("GET", "/v1/merchants/other/balances/USD", token=self.token)
        self.assertIn(status, (401, 403, 404))
        status, _ = call("GET", self.base + "/balances/USD")
        self.assertEqual(status, 401)
        status, _ = call("POST", self.ops + "/approve", {})
        self.assertEqual(status, 401)

    def test_settlement_and_payout_lifecycle(self):
        payment = self.capture()
        balance = self.balance()
        self.assertEqual((balance["pendingMinor"], balance["availableMinor"]), (1000, 0))
        beneficiary = self.beneficiary()
        body = {"beneficiaryId": beneficiary["id"], "amountMinor": 700, "scenario": "APPROVE"}
        status, _ = call("POST", self.base + "/payouts", body, self.token, key())
        self.assertIn(status, (400, 409))
        settled = self.expect(*self.settle(payment), 200)
        self.assertEqual(settled["status"], "COMPLETED")
        self.assertEqual(settled["amountMinor"], 1000)
        self.assertEqual(self.balance()["availableMinor"], 1000)
        payout_key = key()
        payout = self.expect(*call("POST", self.base + "/payouts", body, self.token, payout_key), 201)
        replay = self.expect(*call("POST", self.base + "/payouts", body, self.token, payout_key), 201)
        self.assertEqual(payout["id"], replay["id"])
        self.assertEqual(payout["status"], "REQUESTED")
        balance = self.balance()
        self.assertEqual((balance["availableMinor"], balance["reservedMinor"]), (300, 700))
        for action, state in (("approve", "APPROVED"), ("execute", "COMPLETED")):
            result = self.expect(*call("POST", self.ops + "/payouts/" + payout["id"] + "/" + action, {}, ops=True), 200)
            self.assertEqual(result["status"], state)
        self.assertEqual(self.balance()["reservedMinor"], 0)

    def test_reject_releases_reserved_funds(self):
        payment = self.capture()
        self.expect(*self.settle(payment), 200)
        beneficiary = self.beneficiary()
        payout = self.expect(*call("POST", self.base + "/payouts", {"beneficiaryId": beneficiary["id"], "amountMinor": 400, "scenario": "APPROVE"}, self.token, key()), 201)
        result = self.expect(*call("POST", self.ops + "/payouts/" + payout["id"] + "/reject", {}, ops=True), 200)
        self.assertEqual(result["status"], "REJECTED")
        balance = self.balance()
        self.assertEqual((balance["availableMinor"], balance["reservedMinor"]), (1000, 0))

    def test_refunds_before_and_after_settlement(self):
        payment = self.capture()
        request_key = key()
        refund = self.expect(*self.refund(payment, 200, request_key), 200)
        replay = self.expect(*self.refund(payment, 200, request_key), 200)
        self.assertEqual(refund["id"], replay["id"])
        self.assertEqual(refund["status"], "COMPLETED")
        self.assertEqual(self.balance()["pendingMinor"], 800)
        self.expect(*self.settle(payment), 200)
        self.expect(*self.refund(payment, 300), 200)
        self.assertEqual(self.balance()["availableMinor"], 500)
        refunds = self.expect(*call("GET", self.base + "/payments/" + payment + "/refunds", token=self.token), 200)
        self.assertEqual(len(refunds), 2)
        movement = self.expect(*call("GET", self.base + "/movements/" + refund["id"], token=self.token), 200)
        self.assertEqual(movement["id"], refund["id"])

    def test_concurrent_refunds_cannot_exceed_capture(self):
        payment = self.capture()
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: self.refund(payment, 700), range(2)))
        self.assertEqual(sorted(status for status, _ in results), [200, 409], results)
        self.assertEqual(self.balance()["pendingMinor"], 300)

    def assert_balanced(self, movement_id):
        entries = self.expect(*call("GET", self.base + "/movements/" + movement_id + "/journal", token=self.token), 200)
        self.assertTrue(entries)
        for entry in entries:
            debit = sum(p["amountMinor"] for p in entry["postings"] if p["side"] == "DEBIT")
            credit = sum(p["amountMinor"] for p in entry["postings"] if p["side"] == "CREDIT")
            self.assertGreater(debit, 0)
            self.assertEqual(debit, credit)

    def test_fee_settlement_reordered_replay_and_duplicate(self):
        first, second = self.capture(1000), self.capture(500)
        request_key = key()
        body = {"currency": "USD", "paymentIds": [first, second], "feeMinor": 100}
        result = self.expect(*call("POST", self.ops + "/settlements", body, key=request_key, ops=True), 200)
        replay = self.expect(*call("POST", self.ops + "/settlements", {**body, "paymentIds": [second, first]}, key=request_key, ops=True), 200)
        self.assertEqual(result["id"], replay["id"])
        self.assertEqual((result["amountMinor"], result["feeMinor"]), (1500, 100))
        self.assertEqual(self.balance()["availableMinor"], 1400)
        status, _ = self.settle(first)
        self.assertEqual(status, 409)
        self.assert_balanced(result["id"])

    def test_declined_refund_releases_hold(self):
        payment = self.capture()
        path = self.base + "/payments/" + payment + "/refunds"
        declined = self.expect(*call("POST", path, {"amountMinor": 700, "scenario": "DECLINE"}, self.token, key()), 200)
        self.assertEqual(declined["status"], "DECLINED")
        self.assertEqual(self.balance()["pendingMinor"], 1000)
        result = self.expect(*self.refund(payment, 1000), 200)
        self.assert_balanced(result["id"])

    def test_timeout_refund_and_payout_retry(self):
        payment = self.capture()
        path = self.base + "/payments/" + payment + "/refunds"
        request_key = key()
        body = {"amountMinor": 200, "scenario": "TIMEOUT_ONCE"}
        status, _ = call("POST", path, body, self.token, request_key)
        self.assertEqual(status, 503)
        refund = self.expect(*call("POST", path, body, self.token, request_key), 200)
        self.assertEqual(refund["status"], "COMPLETED")
        self.expect(*self.settle(payment), 200)
        beneficiary = self.beneficiary()
        payout = self.expect(*call("POST", self.base + "/payouts", {"beneficiaryId": beneficiary["id"], "amountMinor": 300, "scenario": "TIMEOUT_ONCE"}, self.token, key()), 201)
        self.expect(*call("POST", self.ops + "/payouts/" + payout["id"] + "/approve", {}, ops=True), 200)
        path = self.ops + "/payouts/" + payout["id"] + "/execute"
        status, _ = call("POST", path, {}, ops=True)
        self.assertEqual(status, 503)
        done = self.expect(*call("POST", path, {}, ops=True), 200)
        self.assertEqual(done["status"], "COMPLETED")
        self.assert_balanced(done["id"])

    def test_concurrent_payouts_reserve_once(self):
        self.expect(*self.settle(self.capture()), 200)
        beneficiary = self.beneficiary()
        body = {"beneficiaryId": beneficiary["id"], "amountMinor": 700, "scenario": "APPROVE"}
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda _: call("POST", self.base + "/payouts", body, self.token, key()), range(2)))
        self.assertEqual(sorted(status for status, _ in results), [201, 409], results)
        balance = self.balance()
        self.assertEqual((balance["availableMinor"], balance["reservedMinor"]), (300, 700))

    def test_revocation_and_suspension(self):
        issued = self.expect(*call("POST", self.ops + "/api-keys", {"name": "temporary", "role": "READ_ONLY"}, ops=True), 201)
        self.expect(*call("DELETE", self.ops + "/api-keys/" + issued["id"], ops=True), 204)
        status, _ = call("GET", self.base + "/balances/USD", token=issued["token"])
        self.assertEqual(status, 401)
        suspended = self.expect(*call("POST", self.ops + "/suspend", {"reason": "review"}, ops=True), 200)
        self.assertEqual(suspended["status"], "SUSPENDED")
        status, _ = call("GET", self.base + "/balances/USD", token=self.token)
        self.assertIn(status, (401, 403))
        resumed = self.expect(*call("POST", self.ops + "/resume", {"reason": "review complete"}, ops=True), 200)
        self.assertEqual(resumed["status"], "ACTIVE")
        self.balance()

    def test_idempotency_shared_across_payments_and_movements(self):
        request_key = key()
        payment = self.expect(*call("POST", self.base + "/payments", {"amountMinor": 1000, "currency": "USD"}, self.token, request_key), 201)
        status, _ = call("POST", self.base + "/beneficiaries", {"name": "Primary", "bankReference": "bank", "currency": "USD"}, self.token, request_key)
        self.assertEqual(status, 409)
        beneficiary_key = key()
        self.expect(*call("POST", self.base + "/beneficiaries", {"name": "Primary", "bankReference": "bank", "currency": "USD"}, self.token, beneficiary_key), 201)
        status, _ = call("POST", self.base + "/payments/" + payment["id"] + "/authorize", {}, self.token, beneficiary_key)
        self.assertEqual(status, 409)

    def test_member_sessions_challenge_role_and_revocation(self):
        invitation = self.expect(*call("POST", self.ops + "/members", {
            "email": "reader@example.test", "displayName": "Reader", "role": "READ_ONLY"
        }, ops=True), 201)
        member = invitation["member"]
        self.assertEqual(member["email"], "reader@example.test")
        self.assertEqual(member["status"], "INVITED")
        challenge = invitation["challengeToken"]
        session = self.expect(*call("POST", "/v1/auth/sessions", {"challengeToken": challenge}), 201)
        self.assertEqual(session["merchantId"], self.merchant)
        self.assertEqual(session["memberId"], member["id"])
        self.assertTrue(session["expiresAt"])
        token = session["token"]
        status, _ = call("POST", "/v1/auth/sessions", {"challengeToken": challenge})
        self.assertIn(status, (401, 409))
        self.expect(*call("GET", self.base + "/balances/USD", token=token), 200)
        status, _ = call("POST", self.base + "/payments", {"amountMinor": 100, "currency": "USD"}, token, key())
        self.assertEqual(status, 403)
        status, _ = call("GET", "/v1/merchants/another_merchant/balances/USD", token=token)
        self.assertIn(status, (401, 403, 404))

        member_path = self.ops + "/members/" + member["id"]
        updated = self.expect(*call("PATCH", member_path + "/role", {"role": "PAYMENTS"}, ops=True), 200)
        self.assertEqual(updated["role"], "PAYMENTS")
        self.expect(*call("POST", self.base + "/payments", {"amountMinor": 100, "currency": "USD"}, token, key()), 201)
        login = self.expect(*call("POST", member_path + "/login-challenges", {}, ops=True), 201)
        second = self.expect(*call("POST", "/v1/auth/sessions", {"challengeToken": login["challengeToken"]}), 201)
        self.expect(*call("DELETE", "/v1/auth/sessions/current", token=second["token"]), 204)
        status, _ = call("GET", self.base + "/balances/USD", token=second["token"])
        self.assertEqual(status, 401)
        self.expect(*call("DELETE", member_path, ops=True), 204)
        status, _ = call("GET", self.base + "/balances/USD", token=token)
        self.assertIn(status, (401, 403))


if __name__ == "__main__":
    unittest.main()
