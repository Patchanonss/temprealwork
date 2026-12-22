#!/usr/bin/env python3
"""Live OpenAPI 3.0 contract conformance tests against the running Meridian gateway."""
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest
import urllib.error
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]
GATEWAY = os.getenv("GATEWAY_URL", "http://127.0.0.1:8083").rstrip("/")
OPS_SECRET = os.getenv("OPS_SECRET", "local-ops-secret")


def load_openapi_docs():
    paths = sorted((ROOT / "contracts/openapi").glob("*.yaml"))
    ruby = (
        "require 'yaml'; require 'json'; "
        "puts JSON.generate(ARGV.map { |f| [File.basename(f), YAML.safe_load(File.read(f), aliases: true)] }.to_h)"
    )
    out = subprocess.check_output(["ruby", "-e", ruby, *map(str, paths)], text=True)
    return json.loads(out)


def resolve_ref(ref, doc):
    target = doc
    for part in ref[2:].split("/"):
        part = part.replace("~1", "/").replace("~0", "~")
        target = target[part]
    return target


def validate_schema(value, schema, doc, path="$"):
    if not isinstance(schema, dict):
        return
    if value is None and (schema.get("nullable") or schema.get("type") == "null"):
        return
    if "$ref" in schema:
        validate_schema(value, resolve_ref(schema["$ref"], doc), doc, path)
        return
    if value is None:
        if "type" in schema:
            raise AssertionError(f"{path}: unexpected null for type {schema['type']}")
        return
    expected_type = schema.get("type")
    if expected_type == "object":
        if not isinstance(value, dict):
            raise AssertionError(f"{path}: expected object, got {type(value).__name__}")
        for req in schema.get("required", []):
            if req not in value:
                raise AssertionError(f"{path}: missing required field {req!r}")
        for prop, prop_schema in schema.get("properties", {}).items():
            if prop in value:
                validate_schema(value[prop], prop_schema, doc, f"{path}.{prop}")
    elif expected_type == "array":
        if not isinstance(value, list):
            raise AssertionError(f"{path}: expected array, got {type(value).__name__}")
        item_schema = schema.get("items")
        if item_schema:
            for idx, item in enumerate(value):
                validate_schema(item, item_schema, doc, f"{path}[{idx}]")
    elif expected_type == "string":
        if not isinstance(value, str):
            raise AssertionError(f"{path}: expected string, got {type(value).__name__}")
        if "enum" in schema and value not in schema["enum"]:
            raise AssertionError(f"{path}: {value!r} not in enum {schema['enum']}")
    elif expected_type == "integer":
        if not isinstance(value, int) or isinstance(value, bool):
            raise AssertionError(f"{path}: expected integer, got {type(value).__name__}")
    elif expected_type == "number":
        if not isinstance(value, (int, float)) or isinstance(value, bool):
            raise AssertionError(f"{path}: expected number, got {type(value).__name__}")
    elif expected_type == "boolean":
        if not isinstance(value, bool):
            raise AssertionError(f"{path}: expected boolean, got {type(value).__name__}")


def http_json(method, path, body=None, headers=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(
        GATEWAY + path,
        data=data,
        method=method,
        headers={"Content-Type": "application/json", "Accept": "application/json", **(headers or {})},
    )
    try:
        resp = urllib.request.urlopen(req, timeout=15)
    except urllib.error.HTTPError as err:
        resp = err
    with resp:
        raw = resp.read()
        parsed = json.loads(raw) if raw else None
        return resp.status, dict(resp.headers), parsed


class LiveOpenApiConformanceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.docs = load_openapi_docs()
        cls.ops_headers = {"X-Ops-Secret": OPS_SECRET}
        cls.merchant_id = "contract_" + uuid.uuid4().hex[:12]

        status, _, _ = http_json(
            "POST",
            "/ops/v1/merchants",
            {"merchantId": cls.merchant_id, "legalName": "Contract Test Co", "country": "US"},
            cls.ops_headers,
        )
        assert status == 201, f"Failed to create merchant: {status}"
        for action in ("submit", "approve"):
            s, _, _ = http_json("POST", f"/ops/v1/merchants/{cls.merchant_id}/{action}", {}, cls.ops_headers)
            assert s == 200, f"Failed {action}: {s}"
        s, _, key = http_json(
            "POST",
            f"/ops/v1/merchants/{cls.merchant_id}/api-keys",
            {"name": "contract", "role": "ADMIN"},
            cls.ops_headers,
        )
        assert s == 201 and key and key.get("token"), f"Failed to issue key: {s}"
        cls.merchant_headers = {"Authorization": "Bearer " + key["token"]}

    def assert_matches_openapi(self, doc_name, path_template, method, status, payload):
        doc = self.docs[doc_name]
        self.assertIn(path_template, doc["paths"], f"{path_template} missing in {doc_name}")
        op = doc["paths"][path_template][method.lower()]
        responses = op.get("responses", {})
        resp_spec = responses.get(str(status)) or responses.get("default")
        self.assertIsNotNone(resp_spec, f"{doc_name} {method} {path_template} missing status {status}")
        if "$ref" in resp_spec:
            resp_spec = resolve_ref(resp_spec["$ref"], doc)
        content = resp_spec.get("content", {})
        json_media = content.get("application/json")
        if json_media and "schema" in json_media:
            validate_schema(payload, json_media["schema"], doc, f"{doc_name}:{path_template}:{status}")

    def test_operational_health_conformance(self):
        status, _, body = http_json("GET", "/ops/v1/operational-health", headers=self.ops_headers)
        self.assertEqual(status, 200)
        self.assert_matches_openapi("operations-health.yaml", "/ops/v1/operational-health", "get", status, body)

    def test_merchant_management_conformance(self):
        status, _, body = http_json("GET", f"/ops/v1/merchants/{self.merchant_id}", headers=self.ops_headers)
        self.assertEqual(status, 200)
        self.assert_matches_openapi("merchant-management.yaml", "/ops/v1/merchants/{merchantId}", "get", status, body)

    def test_payments_v1_and_v2_conformance(self):
        # v1 create + authorize + capture
        base_v1 = f"/v1/merchants/{self.merchant_id}/payments"
        s, _, created = http_json(
            "POST",
            base_v1,
            {"amountMinor": 2500, "currency": "USD", "scenario": "APPROVE"},
            {**self.merchant_headers, "Idempotency-Key": str(uuid.uuid4())},
        )
        self.assertEqual(s, 201)
        self.assert_matches_openapi("financial-core.yaml", "/v1/merchants/{merchantId}/payments", "post", s, created)

        s, _, auth = http_json(
            "POST",
            f"{base_v1}/{created['id']}/authorize",
            {},
            {**self.merchant_headers, "Idempotency-Key": str(uuid.uuid4())},
        )
        self.assertEqual(s, 200)
        self.assert_matches_openapi("financial-core.yaml", "/v1/merchants/{merchantId}/payments/{id}/authorize", "post", s, auth)

        # v2 create + list
        base_v2 = f"/v2/merchants/{self.merchant_id}/payments"
        s, _, created_v2 = http_json(
            "POST",
            base_v2,
            {"amountMinor": 4000, "currency": "USD", "scenario": "APPROVE"},
            {**self.merchant_headers, "Idempotency-Key": str(uuid.uuid4())},
        )
        self.assertEqual(s, 201)
        self.assert_matches_openapi("payments-v2.yaml", "/v2/merchants/{merchantId}/payments", "post", s, created_v2)

        s, _, page_v2 = http_json("GET", base_v2 + "?limit=10", headers=self.merchant_headers)
        self.assertEqual(s, 200)
        self.assert_matches_openapi("payments-v2.yaml", "/v2/merchants/{merchantId}/payments", "get", s, page_v2)

    def test_balances_risk_and_routing_conformance(self):
        s, _, bal = http_json("GET", f"/v1/merchants/{self.merchant_id}/balances/USD", headers=self.merchant_headers)
        self.assertEqual(s, 200)
        self.assert_matches_openapi("money-movement.yaml", "/v1/merchants/{merchantId}/balances/{currency}", "get", s, bal)

        s, _, pol = http_json(
            "PUT",
            f"/ops/v1/merchants/{self.merchant_id}/risk-policies/USD",
            {"maxAmountMinor": 500000, "reviewAmountMinor": 100000, "velocityLimit": 100, "windowSeconds": 3600},
            self.ops_headers,
        )
        self.assertEqual(s, 200)
        self.assert_matches_openapi("risk.yaml", "/ops/v1/merchants/{merchantId}/risk-policies/{currency}", "put", s, pol)

        s, _, route = http_json(
            "PUT",
            f"/ops/v1/merchants/{self.merchant_id}/provider-routes/USD",
            {"provider": "CARD_SIMULATOR"},
            self.ops_headers,
        )
        self.assertEqual(s, 200)
        self.assert_matches_openapi("provider-routing.yaml", "/ops/v1/merchants/{merchantId}/provider-routes/{currency}", "put", s, route)

    def test_webhooks_and_reporting_conformance(self):
        s, _, sub = http_json(
            "POST",
            f"/v1/merchants/{self.merchant_id}/webhook-subscriptions",
            {
                "name": "Contract Sub",
                "url": f"http://notification-service:8084/simulator/webhooks/{self.merchant_id}/success",
                "eventTypes": ["payment.captured"],
            },
            self.merchant_headers,
        )
        self.assertEqual(s, 201)
        self.assert_matches_openapi("webhooks.yaml", "/v1/merchants/{merchantId}/webhook-subscriptions", "post", s, sub)

        from datetime import datetime, timedelta, timezone
        now = datetime.now(timezone.utc)
        from_ts = (now - timedelta(days=7)).strftime("%Y-%m-%dT%H:%M:%SZ")
        to_ts = (now + timedelta(days=1)).strftime("%Y-%m-%dT%H:%M:%SZ")
        s, _, stmt = http_json(
            "GET",
            f"/v1/merchants/{self.merchant_id}/reports/statement?currency=USD&from={from_ts}&to={to_ts}",
            headers=self.merchant_headers,
        )
        self.assertEqual(s, 200)
        self.assert_matches_openapi("reporting.yaml", "/v1/merchants/{merchantId}/reports/statement", "get", s, stmt)


if __name__ == "__main__":
    unittest.main()
