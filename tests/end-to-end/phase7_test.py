"""Black-box end-to-end tests for Phase 7: service extraction, RBAC, KYC, sessions, and explainable risk."""
import datetime
import json
import os
import unittest
import urllib.error
import urllib.request
import uuid

GATEWAY = os.getenv("GATEWAY_URL", "http://127.0.0.1:8083").rstrip("/")
MERCHANT_MS = os.getenv("MERCHANT_MANAGEMENT_URL", "http://127.0.0.1:8085").rstrip("/")
RISK_MS = os.getenv("RISK_ENGINE_URL", "http://127.0.0.1:8086").rstrip("/")
OPS_SECRET = os.getenv("OPS_SECRET", "local-ops-secret")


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


def iso_days(days):
    return (datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(days=days)).isoformat().replace("+00:00", "Z")


class Phase7CrossServiceTest(unittest.TestCase):
    def ops_headers(self, token=None):
        return {"Authorization": "Bearer " + token} if token else {"X-Ops-Secret": OPS_SECRET}

    def create_operator(self, role):
        email = f"{role.lower()}_{uuid.uuid4().hex[:8]}@meridian.test"
        pw = "SecurePass#2026"
        status, op = call(GATEWAY, "POST", "/ops/v1/operators", {
            "email": email, "displayName": role + " User", "role": role, "password": pw
        }, self.ops_headers())
        self.assertEqual(status, 201, op)
        status, session = call(GATEWAY, "POST", "/ops/v1/operators/sessions", {"email": email, "password": pw})
        self.assertEqual(status, 201, session)
        return op, session["token"]

    def test_service_readiness_and_outbox_queues(self):
        for base in (MERCHANT_MS, RISK_MS, GATEWAY):
            status, body = call(base, "GET", "/ready")
            self.assertEqual(status, 200, body)
        for base in (MERCHANT_MS, RISK_MS):
            status, body = call(base, "GET", "/internal/v1/health/queues")
            self.assertEqual(status, 200, body)
            self.assertIn("migrations", body)
            self.assertIn("queues", body)

    def test_operator_rbac_and_four_eyes_approval(self):
        _, reader_tok = self.create_operator("OPS_READ_ONLY")
        _, admin_a_tok = self.create_operator("OPS_ADMIN")
        _, admin_b_tok = self.create_operator("OPS_ADMIN")

        merchant = "p7_rb_" + uuid.uuid4().hex[:10]
        # Read-only operator cannot create merchants.
        status, _ = call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": merchant, "legalName": "RBAC Test", "country": "US"
        }, self.ops_headers(reader_tok))
        self.assertEqual(status, 403)

        status, created = call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": merchant, "legalName": "RBAC Test", "country": "US"
        }, self.ops_headers(admin_a_tok))
        self.assertEqual(status, 201, created)
        status, _ = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/submit", {}, self.ops_headers(admin_a_tok))
        self.assertEqual(status, 200)

        status, approval = call(GATEWAY, "POST", "/ops/v1/approvals", {
            "merchantId": merchant,
            "actionType": "MERCHANT_APPROVE",
            "resourceType": "MERCHANT",
            "resourceId": merchant,
            "reason": "Ready to go live"
        }, self.ops_headers(admin_a_tok))
        self.assertEqual(status, 201, approval)

        # Self-approval must fail with 409 four_eyes_violation.
        status, denied = call(GATEWAY, "POST", f"/ops/v1/approvals/{approval['id']}/approve",
                              {"reason": "self approve"}, self.ops_headers(admin_a_tok))
        self.assertEqual(status, 409, denied)
        self.assertEqual(denied["code"], "four_eyes_violation")

        # Peer admin approval activates the merchant.
        status, decided = call(GATEWAY, "POST", f"/ops/v1/approvals/{approval['id']}/approve",
                               {"reason": "peer verified"}, self.ops_headers(admin_b_tok))
        self.assertEqual(status, 200, decided)
        self.assertEqual(decided["status"], "APPROVED")
        status, profile = call(GATEWAY, "GET", f"/ops/v1/merchants/{merchant}", headers=self.ops_headers(reader_tok))
        self.assertEqual(status, 200)
        self.assertEqual(profile["status"], "ACTIVE")

    def test_kyc_country_enforcement_blocks_incomplete_approval(self):
        merchant = "p7_kyc_" + uuid.uuid4().hex[:10]
        # CY is seeded with enforce_on_approve = TRUE and requires 4 documents + taxId.
        status, created = call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": merchant, "legalName": "Cyprus Holdings", "country": "CY", "taxId": "CY-998877"
        }, self.ops_headers())
        self.assertEqual(status, 201, created)
        call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/submit", {}, self.ops_headers())

        status, err = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/approve", {}, self.ops_headers())
        self.assertEqual(status, 409, err)
        self.assertEqual(err["code"], "kyc_incomplete")

        status, eval_body = call(GATEWAY, "GET", f"/ops/v1/merchants/{merchant}/kyc/status", headers=self.ops_headers())
        self.assertEqual(status, 200)
        self.assertFalse(eval_body["complete"])
        for doc_type in eval_body["requiredDocuments"]:
            status, doc = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/kyc/documents", {
                "documentType": doc_type,
                "referenceNumber": "REF-" + uuid.uuid4().hex[:8],
                "issuingCountry": "CY",
                "storageUri": "s3://meridian-kyc/" + doc_type.lower() + ".pdf",
                "issuedAt": iso_days(-10),
                "expiresAt": iso_days(300)
            }, self.ops_headers())
            self.assertEqual(status, 201, doc)
            status, verified = call(GATEWAY, "POST",
                                    f"/ops/v1/merchants/{merchant}/kyc/documents/{doc['id']}/verify",
                                    {"reason": "looks valid"}, self.ops_headers())
            self.assertEqual(status, 200, verified)

        status, approved = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/approve", {}, self.ops_headers())
        self.assertEqual(status, 200, approved)
        self.assertEqual(approved["status"], "ACTIVE")

    def test_key_rotation_grace_window_and_session_revocation(self):
        merchant = "p7_id_" + uuid.uuid4().hex[:10]
        call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": merchant, "legalName": "Identity Co", "country": "US"
        }, self.ops_headers())
        call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/submit", {}, self.ops_headers())
        call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/approve", {}, self.ops_headers())

        status, key1 = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/api-keys", {
            "name": "primary", "role": "PAYMENTS", "scopes": ["payments:read", "payments:write"]
        }, self.ops_headers())
        self.assertEqual(status, 201, key1)
        status, rotated = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/api-keys/{key1['id']}/rotate",
                               {"graceSeconds": 300}, self.ops_headers())
        self.assertEqual(status, 201, rotated)
        # Both old and new keys work during grace window.
        for token in (key1["token"], rotated["newKey"]["token"]):
            status, _ = call(GATEWAY, "GET", f"/v1/merchants/{merchant}/payments",
                             headers={"Authorization": "Bearer " + token})
            self.assertEqual(status, 200)

        # Invite member, create session, list active sessions, revoke one by id.
        status, invite = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/members", {
            "email": f"user_{uuid.uuid4().hex[:6]}@example.com", "displayName": "Alice", "role": "READ_ONLY"
        }, self.ops_headers())
        self.assertEqual(status, 201, invite)
        status, session = call(GATEWAY, "POST", "/v1/auth/sessions", {"challengeToken": invite["challengeToken"]})
        self.assertEqual(status, 201, session)
        status, active = call(GATEWAY, "GET", f"/ops/v1/merchants/{merchant}/sessions", headers=self.ops_headers())
        self.assertEqual(status, 200)
        self.assertTrue(any(s["id"] == session["sessionId"] for s in active))
        status, _ = call(GATEWAY, "DELETE", f"/ops/v1/merchants/{merchant}/sessions/{session['sessionId']}",
                         headers=self.ops_headers())
        self.assertEqual(status, 204)
        status, active_after = call(GATEWAY, "GET", f"/ops/v1/merchants/{merchant}/sessions", headers=self.ops_headers())
        self.assertEqual(status, 200)
        self.assertFalse(any(s["id"] == session["sessionId"] for s in active_after))

    def test_risk_explainability_shadow_rules_assignment_and_escalation(self):
        merchant = "p7_rk_" + uuid.uuid4().hex[:10]
        call(GATEWAY, "POST", "/ops/v1/merchants", {
            "merchantId": merchant, "legalName": "Risk Co", "country": "US"
        }, self.ops_headers())
        call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/submit", {}, self.ops_headers())
        call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/approve", {}, self.ops_headers())
        _, key_body = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/api-keys", {
            "name": "pay", "role": "PAYMENTS"
        }, self.ops_headers())
        tok = key_body["token"]

        call(GATEWAY, "PUT", f"/ops/v1/merchants/{merchant}/risk-policies/USD", {
            "maxAmountMinor": 50000, "reviewAmountMinor": 10000, "velocityLimit": 10,
            "windowSeconds": 3600, "maxExposureMinor": 40000
        }, self.ops_headers())
        status, rule = call(GATEWAY, "POST", f"/ops/v1/merchants/{merchant}/risk-rules", {
            "name": "shadow-high-value", "ruleType": "AMOUNT_LIMIT", "currency": "USD",
            "thresholdMinor": 5000, "action": "BLOCK", "shadow": True, "priority": 10, "enabled": True
        }, self.ops_headers())
        self.assertEqual(status, 201, rule)

        # Create & authorize a payment triggering REVIEW + shadow rule hit.
        status, payment = call(GATEWAY, "POST", f"/v1/merchants/{merchant}/payments",
                               {"amountMinor": 12000, "currency": "USD"},
                               {"Authorization": "Bearer " + tok, "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 201, payment)
        status, denied = call(GATEWAY, "POST", f"/v1/merchants/{merchant}/payments/{payment['id']}/authorize",
                              {}, {"Authorization": "Bearer " + tok, "Idempotency-Key": uuid.uuid4().hex})
        self.assertEqual(status, 409, denied)
        self.assertEqual(denied["code"], "risk_review_required")

        status, items = call(GATEWAY, "GET", f"/ops/v1/merchants/{merchant}/risk-assessments",
                             headers=self.ops_headers())
        self.assertEqual(status, 200)
        assessment = next(a for a in items if a["paymentId"] == payment["id"])
        status, explanation = call(GATEWAY, "GET",
                                   f"/ops/v1/merchants/{merchant}/risk-assessments/{assessment['id']}/explain",
                                   headers=self.ops_headers())
        self.assertEqual(status, 200, explanation)
        self.assertIn("shadow-high-value", explanation["shadowRulesTriggered"])
        self.assertEqual(explanation["decision"], "REVIEW")

        status, assigned = call(GATEWAY, "POST",
                                f"/ops/v1/merchants/{merchant}/risk-assessments/{assessment['id']}/assign",
                                {"assignee": "analyst@meridian.test"}, self.ops_headers())
        self.assertEqual(status, 200, assigned)
        self.assertEqual(assigned["assignedTo"], "analyst@meridian.test")

        status, escalated = call(GATEWAY, "POST",
                                 f"/ops/v1/merchants/{merchant}/risk-assessments/{assessment['id']}/escalate",
                                 {"level": "ELEVATED", "notes": "Verify invoice"}, self.ops_headers())
        self.assertEqual(status, 200, escalated)
        self.assertEqual(escalated["escalationLevel"], "ELEVATED")


if __name__ == "__main__":
    unittest.main()
