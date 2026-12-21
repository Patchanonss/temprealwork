"""Black-box coverage of the gateway and asynchronous webhooks."""
import hashlib
import datetime
import urllib.parse
import hmac
import json
import os
import time
import unittest
import urllib.error
import urllib.request
import uuid

GATEWAY = os.getenv('GATEWAY_URL', 'http://127.0.0.1:8083').rstrip('/')
NOTIFICATION = os.getenv('NOTIFICATION_URL', 'http://127.0.0.1:8084').rstrip('/')
TARGET_ORIGIN = os.getenv('NOTIFICATION_TARGET_ORIGIN', NOTIFICATION).rstrip('/')
OPS_SECRET = os.getenv('OPS_SECRET', 'local-ops-secret')
NOTIFICATION_SECRET = os.getenv('NOTIFICATION_SECRET', 'local-notification-secret')


def call(base, method, path, body=None, headers=None):
    headers = dict(headers or {})
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        headers['Content-Type'] = 'application/json'
    req = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=10)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        raw = response.read()
        try:
            result = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            result = raw.decode()
        return response.status, result, response.headers


def key():
    return uuid.uuid4().hex


class Phase4Test(unittest.TestCase):
    def setUp(self):
        self.merchant = 'm_' + key()
        self.path = '/v1/merchants/' + self.merchant
        ops = {'X-Ops-Secret': OPS_SECRET}
        status, _, _ = call(GATEWAY, 'POST', '/ops/v1/merchants', {
            'merchantId': self.merchant, 'legalName': 'Webhook Test', 'country': 'US'
        }, ops)
        self.assertEqual(status, 201)
        for action in ('submit', 'approve'):
            status, result, _ = call(GATEWAY, 'POST', '/ops/v1/merchants/' + self.merchant + '/' + action, {}, ops)
            self.assertEqual(status, 200, result)
        status, result, _ = call(GATEWAY, 'POST', '/ops/v1/merchants/' + self.merchant + '/api-keys',
                                  {'name': 'admin', 'role': 'ADMIN'}, ops)
        self.assertEqual(status, 201, result)
        self.auth = {'Authorization': 'Bearer ' + result['token']}

    def subscribe(self, mode):
        status, result, _ = call(GATEWAY, 'POST', self.path + '/webhook-subscriptions', {
            'name': mode, 'url': TARGET_ORIGIN + '/simulator/webhooks/' + self.merchant + '/' + mode,
            'eventTypes': ['payment.captured']
        }, self.auth)
        self.assertEqual(status, 201, result)
        return result

    def capture(self):
        headers = {**self.auth, 'Idempotency-Key': key()}
        status, payment, _ = call(GATEWAY, 'POST', self.path + '/payments', {'amountMinor': 1000, 'currency': 'USD'}, headers)
        self.assertEqual(status, 201, payment)
        for action, body in (('authorize', {}), ('capture', {'amountMinor': 1000})):
            status, result, _ = call(GATEWAY, 'POST', self.path + '/payments/' + payment['id'] + '/' + action,
                                      body, {**self.auth, 'Idempotency-Key': key()})
            self.assertEqual(status, 200, result)
        return payment

    def deliveries(self, subscription):
        status, result, _ = call(GATEWAY, 'GET', self.path + '/webhook-subscriptions/' + subscription + '/deliveries', headers=self.auth)
        self.assertEqual(status, 200, result)
        return result

    def await_delivery(self, subscription):
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            deliveries = self.deliveries(subscription)
            if deliveries and deliveries[0]['status'] == 'DELIVERED':
                return deliveries[0]
            time.sleep(.5)
        self.fail('Webhook delivery did not complete')

    def test_delivery_signature_filter_and_subscription_access(self):
        subscription = self.subscribe('success')
        payment = self.capture()
        delivery = self.await_delivery(subscription['id'])
        self.assertEqual(delivery['eventType'], 'payment.captured')
        self.assertEqual(len(self.deliveries(subscription['id'])), 1)
        status, records, _ = call(NOTIFICATION, 'GET', '/simulator/webhooks/' + self.merchant + '/received',
                                   headers={'X-Notification-Secret': NOTIFICATION_SECRET})
        self.assertEqual(status, 200, records)
        record = next(item for item in records if item['eventId'] == delivery['eventId'])
        body = record['body'] if isinstance(record['body'], str) else json.dumps(record['body'], separators=(',', ':'))
        digest = hmac.new(subscription['signingSecret'].encode(), (str(record['timestamp']) + '.' + body).encode(), hashlib.sha256).hexdigest()
        self.assertEqual(record['signature'], digest)
        self.assertIn(payment['id'], body)
        status, subscriptions, _ = call(GATEWAY, 'GET', self.path + '/webhook-subscriptions', headers=self.auth)
        self.assertEqual(status, 200, subscriptions)
        self.assertTrue(all('signingSecret' not in item for item in subscriptions))
        status, _, _ = call(GATEWAY, 'GET', self.path + '/webhook-subscriptions')
        self.assertEqual(status, 401)
        status, _, _ = call(GATEWAY, 'GET', '/v1/merchants/other/webhook-subscriptions', headers=self.auth)
        self.assertIn(status, (401, 403, 404))
        status, _, _ = call(GATEWAY, 'DELETE', self.path + '/webhook-subscriptions/' + subscription['id'], headers=self.auth)
        self.assertEqual(status, 204)

    def test_retry_flaky_receiver(self):
        subscription = self.subscribe('flaky')
        self.capture()
        delivery = self.await_delivery(subscription['id'])
        self.assertGreaterEqual(delivery['attemptCount'], 2)
        status, attempts, _ = call(GATEWAY, 'GET', self.path + '/webhook-subscriptions/' + subscription['id'] +
                                   '/deliveries/' + delivery['id'] + '/attempts', headers=self.auth)
        self.assertEqual(status, 200, attempts)
        self.assertGreaterEqual(len(attempts), 2)

    def test_provider_route_remains_bound_to_existing_payment(self):
        ops = {'X-Ops-Secret': OPS_SECRET}
        route = '/ops/v1/merchants/' + self.merchant + '/provider-routes/USD'
        status, result, _ = call(GATEWAY, 'PUT', route, {'provider': 'BANK_SIMULATOR'}, ops)
        self.assertEqual(status, 200, result)
        status, payment, _ = call(GATEWAY, 'POST', self.path + '/payments',
                                  {'amountMinor': 1000, 'currency': 'USD'}, {**self.auth, 'Idempotency-Key': key()})
        self.assertEqual(status, 201, payment)
        payment_path = self.path + '/payments/' + payment['id']
        status, assignment, _ = call(GATEWAY, 'GET', payment_path + '/provider', headers=self.auth)
        self.assertEqual(status, 200, assignment)
        self.assertEqual(assignment['provider'], 'BANK_SIMULATOR')
        status, result, _ = call(GATEWAY, 'PUT', route, {'provider': 'CARD_SIMULATOR'}, ops)
        self.assertEqual(status, 200, result)
        for action, body in (('authorize', {}), ('capture', {'amountMinor': 1000}), ('refunds', {'amountMinor': 100})):
            status, result, _ = call(GATEWAY, 'POST', payment_path + '/' + action, body,
                                      {**self.auth, 'Idempotency-Key': key()})
            self.assertEqual(status, 200, result)
        status, assignment, _ = call(GATEWAY, 'GET', payment_path + '/provider', headers=self.auth)
        self.assertEqual(status, 200, assignment)
        self.assertEqual(assignment['provider'], 'BANK_SIMULATOR')
        status, new_payment, _ = call(GATEWAY, 'POST', self.path + '/payments',
                                      {'amountMinor': 500, 'currency': 'USD'}, {**self.auth, 'Idempotency-Key': key()})
        self.assertEqual(status, 201, new_payment)
        status, assignment, _ = call(GATEWAY, 'GET', self.path + '/payments/' + new_payment['id'] + '/provider', headers=self.auth)
        self.assertEqual(status, 200, assignment)
        self.assertEqual(assignment['provider'], 'CARD_SIMULATOR')

    def test_dead_letter_retry_and_disable(self):
        subscription = self.subscribe('fail')
        self.capture()
        deadline = time.monotonic() + 60
        delivery = None
        while time.monotonic() < deadline:
            found = self.deliveries(subscription['id'])
            if found and found[0]['status'] == 'DEAD':
                delivery = found[0]
                break
            time.sleep(.5)
        self.assertIsNotNone(delivery, 'Delivery did not reach DEAD')
        path = self.path + '/webhook-subscriptions/' + subscription['id'] + '/deliveries/' + delivery['id'] + '/retry'
        status, result, _ = call(GATEWAY, 'POST', path, {}, self.auth)
        self.assertIn(status, (200, 202), result)
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            current = self.deliveries(subscription['id'])[0]
            if current['status'] == 'DEAD' and current['attemptCount'] > delivery['attemptCount']:
                break
            time.sleep(.5)
        else:
            self.fail('Retried delivery did not reach DEAD')
        status, _, _ = call(GATEWAY, 'DELETE', self.path + '/webhook-subscriptions/' + subscription['id'], headers=self.auth)
        self.assertEqual(status, 204)
        self.capture()
        time.sleep(3)
        self.assertEqual(len(self.deliveries(subscription['id'])), 1)

    def test_gateway_lists_and_csv_export(self):
        payment = self.capture()
        status, payments, _ = call(GATEWAY, 'GET', self.path + '/payments', headers=self.auth)
        self.assertEqual(status, 200, payments)
        self.assertTrue(any(p['id'] == payment['id'] for p in payments))
        ops = {'X-Ops-Secret': OPS_SECRET}
        status, merchants, _ = call(GATEWAY, 'GET', '/ops/v1/merchants', headers=ops)
        self.assertEqual(status, 200, merchants)
        self.assertTrue(any(m['merchantId'] == self.merchant for m in merchants))
        status, captures, _ = call(GATEWAY, 'GET', '/ops/v1/merchants/' + self.merchant + '/payments?status=CAPTURED', headers=ops)
        self.assertEqual(status, 200, captures)
        self.assertEqual([p['id'] for p in captures], [payment['id']])
        now = datetime.datetime.now(datetime.timezone.utc)
        period = urllib.parse.urlencode({'currency': 'USD',
            'from': (now - datetime.timedelta(days=1)).isoformat(),
            'to': (now + datetime.timedelta(days=1)).isoformat()})
        status, body, headers = call(GATEWAY, 'GET', self.path + '/reports/statement.csv?' + period, headers=self.auth)
        self.assertEqual(status, 200, body)
        self.assertIn('text/csv', headers.get('Content-Type', ''))
        self.assertIn(payment['id'], body)

    def test_gateway_boundaries_and_portals(self):
        status, _, headers = call(GATEWAY, 'GET', '/internal/v1/operations')
        self.assertIn(status, (403, 404))
        self.assertTrue(headers.get('X-Request-Id'))
        status, _, headers = call(GATEWAY, 'GET', '/simulator/webhooks/test/received', headers={'X-Request-Id': 'test-request-42'})
        self.assertIn(status, (403, 404))
        self.assertEqual(headers.get('X-Request-Id'), 'test-request-42')
        for path in ('/merchant/', '/operations/'):
            status, page, _ = call(GATEWAY, 'GET', path)
            self.assertEqual(status, 200)
            self.assertIn('<html', page.lower())


if __name__ == '__main__':
    unittest.main()
