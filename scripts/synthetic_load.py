#!/usr/bin/env python3
"""Create synthetic merchants and exercise concurrent payment workflows via the gateway."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import math
import os
import random
import time
import urllib.error
import urllib.request
import uuid


class Client:
    def __init__(self, base):
        self.base = base.rstrip('/')
        self.ops = {'X-Ops-Secret': os.getenv('OPS_SECRET', 'local-ops-secret')}

    def call(self, method, path, expected, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        request = urllib.request.Request(self.base + path, data=data, method=method,
                                         headers={'Content-Type': 'application/json', **(headers or {})})
        try:
            response = urllib.request.urlopen(request, timeout=20)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            if response.status != expected:
                raise RuntimeError(f'{method} returned {response.status}, expected {expected}; request ID {response.headers.get("X-Request-Id")}')
            payload = response.read()
            return json.loads(payload) if payload else None

    def merchant(self, merchant_id):
        path = '/ops/v1/merchants'
        self.call('POST', path, 201, {'merchantId': merchant_id, 'legalName': 'Synthetic Load Merchant', 'country': 'US'}, self.ops)
        for action in ('submit', 'approve'):
            self.call('POST', f'{path}/{merchant_id}/{action}', 200, {}, self.ops)
        issued = self.call('POST', f'{path}/{merchant_id}/api-keys', 201, {'name': 'load', 'role': 'ADMIN'}, self.ops)
        return {'Authorization': 'Bearer ' + issued['token']}


def payment(client, merchant, auth, prefix, index, amount):
    start = time.monotonic()
    path = f'/v1/merchants/{merchant}/payments'
    body = {'amountMinor': amount, 'currency': 'USD', 'scenario': 'APPROVE'}
    def command(suffix, target, status, payload):
        headers = {**auth, 'Idempotency-Key': f'{prefix}-{index}-{suffix}'}
        return client.call('POST', target, status, payload, headers)
    created = command('create', path, 201, body)
    replay = command('create', path, 201, body)
    if replay['id'] != created['id']:
        raise RuntimeError('Duplicate payment returned a different identity')
    target = path + '/' + created['id']
    command('authorize', target + '/authorize', 200, {})
    captured = command('capture', target + '/capture', 200, {'amountMinor': amount})
    replay = command('capture', target + '/capture', 200, {'amountMinor': amount})
    if captured['status'] != 'CAPTURED' or replay['capturedMinor'] != amount:
        raise RuntimeError('Capture did not converge on the expected amount')
    return merchant, amount, (time.monotonic() - start) * 1000


def positive(value):
    number = int(value)
    if number < 1:
        raise argparse.ArgumentTypeError('must be positive')
    return number


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gateway', default=os.getenv('GATEWAY_URL', 'http://127.0.0.1:8083'))
    parser.add_argument('--merchants', type=positive, default=3)
    parser.add_argument('--payments', type=positive, default=30)
    parser.add_argument('--workers', type=positive, default=4)
    parser.add_argument('--seed', type=int, default=5)
    parser.add_argument('--max-p95-ms', type=positive, help='optional full-workflow latency budget')
    args = parser.parse_args()
    client = Client(args.gateway)
    prefix = 'load_' + uuid.uuid4().hex
    merchants = [f'{prefix}_{index}' for index in range(args.merchants)]
    credentials = {merchant: client.merchant(merchant) for merchant in merchants}
    rng = random.Random(args.seed)
    jobs = [(merchants[index % len(merchants)], index, rng.randint(100, 10000)) for index in range(args.payments)]
    start = time.monotonic()
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        futures = [pool.submit(payment, client, merchant, credentials[merchant], prefix, index, amount)
                   for merchant, index, amount in jobs]
        results = [future.result() for future in futures]
    elapsed = time.monotonic() - start
    totals = dict.fromkeys(merchants, 0)
    for merchant, amount, _ in results:
        totals[merchant] += amount
    for merchant, expected in totals.items():
        balance = client.call('GET', f'/v1/merchants/{merchant}/balances/USD', 200, headers=credentials[merchant])
        if balance['pendingMinor'] != expected or balance['availableMinor'] != 0:
            raise RuntimeError(f'Unexpected balance for {merchant}')
    latencies = sorted(latency for _, _, latency in results)
    p95 = latencies[math.ceil(len(latencies) * .95) - 1]
    print(json.dumps({'run': prefix, 'merchants': len(merchants), 'payments': len(results),
                      'capturedMinor': sum(totals.values()), 'workflowP95Ms': round(p95, 2),
                      'paymentsPerSecond': round(len(results) / elapsed, 2)}, indent=2))
    if args.max_p95_ms and p95 > args.max_p95_ms:
        raise SystemExit('Workflow latency budget exceeded')


if __name__ == '__main__':
    main()
