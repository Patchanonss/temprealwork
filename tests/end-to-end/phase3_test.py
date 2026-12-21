"""Black-box scenarios for Phase 3 financial operations."""
import datetime
import csv
import io
import os
import urllib.request
import urllib.error
import unittest
import urllib.parse
import uuid

import phase2_test
from phase2_test import call, key


def timestamp(days):
    value = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=days)
    return value.isoformat().replace('+00:00', 'Z')


class FinancialOperationsTest(unittest.TestCase):
    setUp = phase2_test.MoneyMovementTest.setUp
    expect = phase2_test.MoneyMovementTest.expect
    create_key = phase2_test.MoneyMovementTest.create_key
    capture = phase2_test.MoneyMovementTest.capture
    balance = phase2_test.MoneyMovementTest.balance
    beneficiary = phase2_test.MoneyMovementTest.beneficiary
    settle = phase2_test.MoneyMovementTest.settle
    refund = phase2_test.MoneyMovementTest.refund
    def dispute(self, payment, amount=500):
        body = {"paymentId": payment, "providerReference": uuid.uuid4().hex,
                "amountMinor": amount, "reason": "fraud", "deadline": timestamp(7)}
        return self.expect(*call("POST", self.ops + "/disputes", body, ops=True), 201)

    def test_risk_review_and_approval(self):
        policy = {"maxAmountMinor": 2000, "reviewAmountMinor": 500,
                  "velocityLimit": 10, "windowSeconds": 3600}
        self.expect(*call("PUT", self.ops + "/risk-policies/USD", policy, ops=True), 200)
        status, payment = call("POST", self.base + "/payments", {"amountMinor": 700, "currency": "USD"}, self.token, key())
        self.assertEqual(status, 201, payment)
        auth_key = key()
        status, result = call("POST", self.base + "/payments/" + payment["id"] + "/authorize", {}, self.token, auth_key)
        self.assertEqual(status, 409, result)
        self.assertEqual(result["code"], "risk_review_required")
        assessments = self.expect(*call("GET", self.ops + "/risk-assessments", ops=True), 200)
        assessment = next(item for item in assessments if item["paymentId"] == payment["id"])
        self.expect(*call("POST", self.ops + "/risk-assessments/" + assessment["id"] + "/approve", {"reason": "reviewed"}, ops=True), 200)
        status, result = call("POST", self.base + "/payments/" + payment["id"] + "/authorize", {}, self.token, auth_key)
        self.assertEqual(status, 200, result)
        self.assertEqual(result["status"], "AUTHORIZED")

    def test_dispute_after_payout_and_reversal(self):
        payment = self.capture()
        self.expect(*self.settle(payment), 200)
        beneficiary = self.beneficiary()
        payout = self.expect(*call("POST", self.base + "/payouts", {"beneficiaryId": beneficiary["id"], "amountMinor": 1000}, self.token, key()), 201)
        for action in ("approve", "execute"):
            self.expect(*call("POST", self.ops + "/payouts/" + payout["id"] + "/" + action, {}, ops=True), 200)
        dispute = self.dispute(payment, 500)
        self.assertEqual(dispute["status"], "OPEN")
        self.assertEqual(self.balance()["outstandingDisputeDebtMinor"], 500)
        path = self.base + "/disputes/" + dispute["id"]
        self.expect(*call("POST", path + "/evidence", {"reference": "order-1", "description": "Delivery record"}, self.token), 201)
        submitted = self.expect(*call("POST", path + "/submit", {}, self.token), 200)
        self.assertEqual(submitted["status"], "EVIDENCE_SUBMITTED")
        won = self.expect(*call("POST", self.ops + "/disputes/" + dispute["id"] + "/resolve", {"outcome": "WON", "reason": "Evidence accepted"}, ops=True), 200)
        self.assertEqual(won["status"], "WON")
        self.assertEqual(self.balance()["outstandingDisputeDebtMinor"], 0)
        status, _ = call("GET", "/v1/merchants/other/disputes/" + dispute["id"], token=self.token)
        self.assertIn(status, (401, 403, 404))

    def test_pre_settlement_dispute_limits_refund(self):
        payment = self.capture()
        self.dispute(payment, 600)
        status, result = self.refund(payment, 500)
        self.assertEqual(status, 409, result)
        settlement = self.expect(*self.settle(payment), 200)
        self.assertEqual(settlement["amountMinor"], 400)

    def test_reconciliation_and_reporting(self):
        payment = self.capture()
        start, end = timestamp(-1), timestamp(1)
        body = {"providerReference": uuid.uuid4().hex, "currency": "USD", "from": start, "to": end,
                "lines": [{"lineId": "capture", "type": "CAPTURE", "reference": payment, "amountMinor": 1000, "feeMinor": 0},
                          {"lineId": "unknown", "type": "CAPTURE", "reference": str(uuid.uuid4()), "amountMinor": 50, "feeMinor": 0}]}
        run = self.expect(*call("POST", self.ops + "/reconciliation-runs", body, ops=True), 201)
        self.assertEqual(run["status"], "EXCEPTIONS")
        self.assertGreaterEqual(run["exceptionCount"], 1)
        base = self.ops + "/reconciliation-runs/" + run["id"]
        exceptions = self.expect(*call("GET", base + "/exceptions", ops=True), 200)
        for exception in exceptions:
            path = base + "/exceptions/" + exception["id"]
            self.expect(*call("POST", path + "/investigate", {"reason": "Provider inquiry"}, ops=True), 200)
            resolved = self.expect(*call("POST", path + "/resolve", {"reason": "Reviewed"}, ops=True), 200)
            self.assertEqual(resolved["status"], "RESOLVED")
        query = urllib.parse.urlencode({"currency": "USD", "from": start, "to": end})
        statement = self.expect(*call("GET", self.base + "/reports/statement?" + query, token=self.token), 200)
        self.assertTrue(any(item["reference"] == payment for item in statement["items"]))
        self.expect(*call("GET", self.ops + "/reports/dashboard?currency=USD", ops=True), 200)

    def test_risk_block_velocity_and_rejection(self):
        policy = {"maxAmountMinor": 2000, "reviewAmountMinor": 1500, "velocityLimit": 1, "windowSeconds": 3600}
        self.expect(*call("PUT", self.ops + "/risk-policies/USD", policy, ops=True), 200)
        self.capture(100)
        path = self.base + "/payments"
        blocked = self.expect(*call("POST", path, {"amountMinor": 2001, "currency": "USD"}, self.token, key()), 201)
        status, result = call("POST", path + "/" + blocked["id"] + "/authorize", {}, self.token, key())
        self.assertEqual((status, result["code"]), (403, "risk_blocked"))
        review = self.expect(*call("POST", path, {"amountMinor": 100, "currency": "USD"}, self.token, key()), 201)
        auth_key = key()
        status, result = call("POST", path + "/" + review["id"] + "/authorize", {}, self.token, auth_key)
        self.assertEqual((status, result["code"]), (409, "risk_review_required"))
        items = self.expect(*call("GET", self.ops + "/risk-assessments", ops=True), 200)
        assessment = next(item for item in items if item["paymentId"] == review["id"])
        self.expect(*call("POST", self.ops + "/risk-assessments/" + assessment["id"] + "/reject", {"reason": "Risk policy"}, ops=True), 200)
        status, _ = call("POST", path + "/" + review["id"] + "/authorize", {}, self.token, auth_key)
        self.assertEqual(status, 403)

    def test_dispute_replay_deadline_and_acceptance(self):
        payment = self.capture()
        body = {"paymentId": payment, "providerReference": uuid.uuid4().hex, "amountMinor": 100,
                "reason": "fraud", "deadline": timestamp(-1)}
        dispute = self.expect(*call("POST", self.ops + "/disputes", body, ops=True), 201)
        replay = self.expect(*call("POST", self.ops + "/disputes", body, ops=True), 201)
        self.assertEqual(dispute["id"], replay["id"])
        status, _ = call("POST", self.ops + "/disputes", {**body, "amountMinor": 101}, ops=True)
        self.assertEqual(status, 409)
        path = self.base + "/disputes/" + dispute["id"]
        status, _ = call("POST", path + "/evidence", {"reference": "late", "description": "Late evidence"}, self.token)
        self.assertEqual(status, 409)
        result = self.expect(*call("POST", path + "/accept", {}, self.token), 200)
        self.assertEqual(result["status"], "LOST")

    def test_dispute_debt_collected_by_later_settlement_and_reversed(self):
        payment = self.capture()
        self.expect(*self.settle(payment), 200)
        beneficiary = self.beneficiary()
        payout = self.expect(*call("POST", self.base + "/payouts", {"beneficiaryId": beneficiary["id"], "amountMinor": 1000}, self.token, key()), 201)
        for action in ("approve", "execute"):
            self.expect(*call("POST", self.ops + "/payouts/" + payout["id"] + "/" + action, {}, ops=True), 200)
        dispute = self.dispute(payment, 500)
        next_payment = self.capture(700)
        self.expect(*self.settle(next_payment), 200)
        self.assertEqual(self.balance()["outstandingDisputeDebtMinor"], 0)
        path = self.base + "/disputes/" + dispute["id"]
        self.expect(*call("POST", path + "/evidence", {"reference": "proof", "description": "Delivery"}, self.token), 201)
        self.expect(*call("POST", path + "/submit", {}, self.token), 200)
        self.expect(*call("POST", self.ops + "/disputes/" + dispute["id"] + "/resolve", {"outcome": "WON", "reason": "Accepted"}, ops=True), 200)
        self.assertEqual(self.balance()["availableMinor"], 700)

    def test_reconciliation_mismatches_and_matched_replay(self):
        first, second = self.capture(1000), self.capture(2000)
        start, end = timestamp(-1), timestamp(1)
        path = self.ops + "/reconciliation-runs"
        common = {"currency": "USD", "from": start, "to": end}
        bad = {**common, "providerReference": uuid.uuid4().hex, "lines": [
            {"lineId": "one", "type": "CAPTURE", "reference": first, "amountMinor": 999, "feeMinor": 2},
            {"lineId": "duplicate", "type": "CAPTURE", "reference": first, "amountMinor": 1000, "feeMinor": 0}]}
        run = self.expect(*call("POST", path, bad, ops=True), 201)
        issues = self.expect(*call("GET", path + "/" + run["id"] + "/exceptions", ops=True), 200)
        self.assertTrue({"AMOUNT_MISMATCH", "FEE_MISMATCH", "DUPLICATE_REFERENCE", "MISSING_PROVIDER"}.issubset({item["type"] for item in issues}))
        good = {**common, "providerReference": uuid.uuid4().hex, "lines": [
            {"lineId": "one", "type": "CAPTURE", "reference": first, "amountMinor": 1000, "feeMinor": 0},
            {"lineId": "two", "type": "CAPTURE", "reference": second, "amountMinor": 2000, "feeMinor": 0}]}
        run = self.expect(*call("POST", path, good, ops=True), 201)
        self.assertEqual(run["status"], "MATCHED")
        replay = self.expect(*call("POST", path, good, ops=True), 201)
        self.assertEqual(replay["id"], run["id"])

    def test_csv_export_authentication_and_tenant_isolation(self):
        payment = self.capture()
        query = urllib.parse.urlencode({"currency": "USD", "from": timestamp(-1), "to": timestamp(1)})
        base = os.getenv("REPORTING_URL", "http://127.0.0.1:8082").rstrip("/")
        path = "/v1/merchants/" + self.merchant + "/reports/statement.csv?" + query
        def fetch(url, token=None):
            request = urllib.request.Request(url, headers={"Authorization": "Bearer " + token} if token else {})
            try:
                with urllib.request.urlopen(request, timeout=15) as response:
                    return response.status, response.read().decode()
            except urllib.error.HTTPError as error:
                return error.code, error.read().decode()
        self.assertEqual(fetch(base + path)[0], 401)
        status, body = fetch(base + path, self.token)
        self.assertEqual(status, 200, body)
        self.assertIn(payment, body)
        self.assertGreaterEqual(len(list(csv.reader(io.StringIO(body)))), 2)
        status, _ = fetch(base + path.replace(self.merchant, "other-merchant"), self.token)
        self.assertIn(status, (401, 403, 404))

    def test_provider_generated_reconciliation_and_replay(self):
        payment = self.capture()
        self.expect(*self.refund(payment, 200), 200)
        self.expect(*self.settle(payment), 200)
        beneficiary = self.beneficiary()
        payout = self.expect(*call("POST", self.base + "/payouts", {
            "beneficiaryId": beneficiary["id"], "amountMinor": 300
        }, self.token, key()), 201)
        for action in ("approve", "execute"):
            self.expect(*call("POST", self.ops + "/payouts/" + payout["id"] + "/" + action, {}, ops=True), 200)
        query = urllib.parse.urlencode({"currency": "USD", "from": timestamp(-1), "to": timestamp(1)})
        path = self.ops + "/reconciliation-runs/from-provider?" + query
        run = self.expect(*call("POST", path, {}, ops=True), 201)
        self.assertEqual(run["status"], "MATCHED")
        lines = self.expect(*call("GET", self.ops + "/reconciliation-runs/" + run["id"] + "/lines", ops=True), 200)
        self.assertEqual({line["type"] for line in lines}, {"CAPTURE", "REFUND", "PAYOUT"})
        replay = self.expect(*call("POST", path, {}, ops=True), 201)
        self.assertEqual(replay["id"], run["id"])


if __name__ == "__main__":
    unittest.main()
