#!/usr/bin/env python3
"""JSON Schema Draft 2020-12 conformance tests for Meridian Kafka & webhook event contracts."""
import json
from pathlib import Path
import re
import unittest
import uuid

ROOT = Path(__file__).resolve().parents[2]
EVENTS_DIR = ROOT / "contracts/events"


def validate_json_schema(instance, schema, path="$"):
    if not isinstance(schema, dict):
        return
    if "const" in schema and instance != schema["const"]:
        raise AssertionError(f"{path}: expected const {schema['const']!r}, got {instance!r}")
    if "enum" in schema and instance not in schema["enum"]:
        raise AssertionError(f"{path}: {instance!r} not in enum {schema['enum']}")
    expected = schema.get("type")
    types = expected if isinstance(expected, list) else ([expected] if expected else [])
    if types:
        ok = False
        for t in types:
            if t == "null" and instance is None:
                ok = True
            elif t == "object" and isinstance(instance, dict):
                ok = True
            elif t == "array" and isinstance(instance, list):
                ok = True
            elif t == "string" and isinstance(instance, str):
                ok = True
            elif t == "integer" and isinstance(instance, int) and not isinstance(instance, bool):
                ok = True
            elif t == "number" and isinstance(instance, (int, float)) and not isinstance(instance, bool):
                ok = True
            elif t == "boolean" and isinstance(instance, bool):
                ok = True
        if not ok:
            raise AssertionError(f"{path}: expected type {expected}, got {type(instance).__name__}")
    if isinstance(instance, str):
        if "minLength" in schema and len(instance) < schema["minLength"]:
            raise AssertionError(f"{path}: string shorter than {schema['minLength']}")
        if "pattern" in schema and not re.search(schema["pattern"], instance):
            raise AssertionError(f"{path}: {instance!r} does not match pattern {schema['pattern']}")
    if isinstance(instance, (int, float)) and not isinstance(instance, bool):
        if "minimum" in schema and instance < schema["minimum"]:
            raise AssertionError(f"{path}: {instance} < minimum {schema['minimum']}")
    if isinstance(instance, dict):
        for req in schema.get("required", []):
            if req not in instance:
                raise AssertionError(f"{path}: missing required key {req!r}")
        props = schema.get("properties", {})
        if schema.get("additionalProperties") is False:
            extra = set(instance.keys()) - set(props.keys())
            if extra:
                raise AssertionError(f"{path}: unexpected additional properties {sorted(extra)}")
        for k, v in instance.items():
            if k in props:
                validate_json_schema(v, props[k], f"{path}.{k}")
    if isinstance(instance, list) and "items" in schema:
        for i, item in enumerate(instance):
            validate_json_schema(item, schema["items"], f"{path}[{i}]")


def sample_for_schema(schema):
    """Build a minimal valid payload matching a Draft 2020-12 event schema."""
    t = schema.get("type")
    if isinstance(t, list):
        t = next((x for x in t if x != "null"), "string")
    if "const" in schema:
        return schema["const"]
    if "enum" in schema:
        return schema["enum"][0]
    if t == "object":
        out = {}
        props = schema.get("properties", {})
        for req in schema.get("required", []):
            out[req] = sample_for_schema(props.get(req, {"type": "string"}))
        return out
    if t == "array":
        return []
    if t == "integer":
        return max(1, int(schema.get("minimum", 1)))
    if t == "number":
        return float(schema.get("minimum", 1))
    if t == "boolean":
        return True
    fmt = schema.get("format", "")
    if fmt == "uuid":
        return str(uuid.uuid4())
    if fmt == "date-time":
        return "2026-12-22T10:00:00Z"
    if schema.get("pattern") == "^[A-Z]{3}$":
        return "USD"
    if schema.get("pattern") == "^[a-z]+\\.[a-z_]+$":
        return "payment.captured"
    return "sample-value"


class EventSchemaConformanceTest(unittest.TestCase):
    def test_all_event_schemas_exist_and_validate_conforming_payloads(self):
        schema_files = sorted(EVENTS_DIR.glob("*.schema.json"))
        self.assertGreaterEqual(len(schema_files), 5)
        for path in schema_files:
            with self.subTest(schema=path.name):
                schema = json.loads(path.read_text())
                self.assertEqual(schema.get("$schema"), "https://json-schema.org/draft/2020-12/schema")
                self.assertEqual(schema.get("type"), "object")
                payload = sample_for_schema(schema)
                validate_json_schema(payload, schema)

    def test_rejects_missing_required_fields_and_wrong_types(self):
        payment_schema = json.loads((EVENTS_DIR / "payment-event-v1.schema.json").read_text())
        valid = sample_for_schema(payment_schema)
        validate_json_schema(valid, payment_schema)

        # Missing required field must fail
        required = payment_schema.get("required", [])
        self.assertTrue(required, "payment-event-v1 schema should have required fields")
        broken = dict(valid)
        broken.pop(required[0])
        with self.assertRaises(AssertionError):
            validate_json_schema(broken, payment_schema)

        # Wrong type must fail
        wrong_type = dict(valid)
        wrong_type[required[0]] = ["not-a-scalar"]
        with self.assertRaises(AssertionError):
            validate_json_schema(wrong_type, payment_schema)


if __name__ == "__main__":
    unittest.main()
