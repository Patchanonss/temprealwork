"""Black-box checks for operational health and gateway access boundaries."""
import json
import os
import unittest
import urllib.error
import urllib.request
import uuid

CORE = os.getenv('CORE_URL', 'http://127.0.0.1:8080').rstrip('/')
GATEWAY = os.getenv('GATEWAY_URL', 'http://127.0.0.1:8083').rstrip('/')
OPS_SECRET = os.getenv('OPS_SECRET', 'local-ops-secret')


def call(base, method, path, body=None, headers=None):
    headers = dict(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers['Content-Type'] = 'application/json'
    request = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(request, timeout=10)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        return response.status, json.loads(raw) if raw else None, response.headers


class OperationalTest(unittest.TestCase):
    def test_readiness_and_operational_health(self):
        for base in (CORE, GATEWAY):
            status, _, _ = call(base, 'GET', '/ready')
            self.assertEqual(status, 200)
        path = '/ops/v1/operational-health'
        for headers in ({}, {'X-Ops-Secret': 'incorrect'}):
            status, _, _ = call(GATEWAY, 'GET', path, headers=headers)
            self.assertEqual(status, 401)
        status, result, headers = call(GATEWAY, 'GET', path, headers={'X-Ops-Secret': OPS_SECRET, 'X-Request-Id': 'phase5-upstream'})
        self.assertEqual(headers.get_all('X-Request-Id'), ['phase5-upstream'])
        self.assertEqual(status, 200, result)
        self.assertEqual(result['status'], 'UP')
        self.assertTrue(result['migrations'])
        for migration in result['migrations']:
            self.assertIn('version', migration)
            self.assertRegex(migration['checksum'], r'^[0-9a-f]{64}$')
        for queue in ('paymentCommands', 'movements', 'webhookDeliveries'):
            self.assertIsInstance(result['queues'][queue], int)
            self.assertGreaterEqual(result['queues'][queue], 0)
        self.assertNotIn(OPS_SECRET, json.dumps(result))

    def test_gateway_boundaries_and_request_id(self):
        status, _, headers = call(GATEWAY, 'GET', '/health', headers={'X-Request-Id': 'phase5-check'})
        self.assertEqual(status, 200)
        self.assertEqual(headers['X-Request-Id'], 'phase5-check')
        status, _, _ = call(GATEWAY, 'POST', '/internal/v1/provider-callbacks', {})
        self.assertEqual(status, 404)
        status, _, _ = call(GATEWAY, 'GET', '/ops/v1/merchants', headers={'X-Ops-Secret': 'incorrect'})
        self.assertEqual(status, 401)

    @unittest.skipUnless(os.getenv('STRICT_MERCHANT_ACCESS') == 'true', 'requires strict core configuration')
    def test_strict_core_rejects_legacy_access(self):
        path = '/v1/merchants/unknown_' + uuid.uuid4().hex + '/payments'
        status, _, _ = call(CORE, 'POST', path, {'amountMinor': 100, 'currency': 'USD'},
                            {'Idempotency-Key': uuid.uuid4().hex})
        self.assertEqual(status, 401)

    def test_read_only_key_and_tenant_isolation(self):
        merchant = 'm_' + uuid.uuid4().hex
        ops = {'X-Ops-Secret': OPS_SECRET}
        status, result, _ = call(GATEWAY, 'POST', '/ops/v1/merchants',
                                 {'merchantId': merchant, 'legalName': 'Security Test', 'country': 'US'}, ops)
        self.assertEqual(status, 201, result)
        for action in ('submit', 'approve'):
            status, result, _ = call(GATEWAY, 'POST', '/ops/v1/merchants/' + merchant + '/' + action, {}, ops)
            self.assertEqual(status, 200, result)
        status, result, _ = call(GATEWAY, 'POST', '/ops/v1/merchants/' + merchant + '/api-keys',
                                 {'name': 'reader', 'role': 'READ_ONLY'}, ops)
        self.assertEqual(status, 201, result)
        auth = {'Authorization': 'Bearer ' + result['token'], 'Idempotency-Key': uuid.uuid4().hex}
        status, _, _ = call(GATEWAY, 'POST', '/v1/merchants/' + merchant + '/payments',
                            {'amountMinor': 100, 'currency': 'USD'}, auth)
        self.assertEqual(status, 403)
        status, _, _ = call(GATEWAY, 'GET', '/v1/merchants/other/balances/USD', headers=auth)
        self.assertIn(status, (401, 403, 404))


if __name__ == '__main__':
    unittest.main()
