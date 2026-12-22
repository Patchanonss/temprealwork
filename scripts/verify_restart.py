#!/usr/bin/env python3
"""Verify migration checksums, merchant data and payment recovery across a service restart."""
import argparse
import json
import os
import subprocess
import time
import urllib.error
import urllib.request
import uuid


def request(base, path, body=None, headers=None):
    headers = headers or {'X-Ops-Secret': os.getenv('OPS_SECRET', 'local-ops-secret')}
    if body is not None:
        headers['Content-Type'] = 'application/json'
    req = urllib.request.Request(base + path, headers=headers,
                                 data=json.dumps(body).encode() if body is not None else None)
    with urllib.request.urlopen(req, timeout=5) as response:
        return json.load(response)


def await_ready(base):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        try:
            if request(base, '/ready')['status'] == 'UP':
                return
        except (OSError, ValueError):
            time.sleep(1)
    raise RuntimeError('Core did not become ready')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--core', default=os.getenv('CORE_URL', 'http://127.0.0.1:8080'))
    parser.add_argument('--merchant-url', default=os.getenv('MERCHANT_MANAGEMENT_URL', 'http://127.0.0.1:8085'))
    parser.add_argument('command', nargs=argparse.REMAINDER, help='explicit restart command after --')
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ['--'] else args.command
    if not command:
        parser.error('restart command required')
    base = args.core.rstrip('/')
    merchant_base = args.merchant_url.rstrip('/')
    await_ready(base)
    await_ready(merchant_base)
    merchant_id = 'restart_' + uuid.uuid4().hex
    merchant = request(merchant_base, '/ops/v1/merchants', {'merchantId': merchant_id, 'legalName': 'Restart Verification', 'country': 'US'})
    ops_path = '/ops/v1/merchants/' + merchant_id
    for action in ('submit', 'approve'):
        merchant = request(merchant_base, ops_path + '/' + action, {})
    key = request(merchant_base, ops_path + '/api-keys', {'name': 'restart', 'role': 'ADMIN'})
    auth = {'Authorization': 'Bearer ' + key['token']}
    payment_path = '/v1/merchants/' + merchant_id + '/payments'
    payment = request(base, payment_path, {'amountMinor': 1000, 'currency': 'USD', 'scenario': 'TIMEOUT_ONCE'},
                      {**auth, 'Idempotency-Key': uuid.uuid4().hex})
    payment_path += '/' + payment['id']
    command_key = uuid.uuid4().hex
    try:
        request(base, payment_path + '/authorize', {}, {**auth, 'Idempotency-Key': command_key})
    except urllib.error.HTTPError as error:
        if error.code != 503:
            raise
    else:
        raise RuntimeError('Expected simulated unknown provider outcome')
    before = request(base, '/ops/v1/operational-health')['migrations']
    subprocess.run(command, check=True)
    await_ready(base)
    after = request(base, '/ops/v1/operational-health')['migrations']
    if not before or before != after:
        raise RuntimeError('Migration history changed during restart')
    if request(merchant_base, '/ops/v1/merchants/' + merchant_id) != merchant:
        raise RuntimeError('Merchant state changed during restart')
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        payment = request(base, payment_path, headers=auth)
        if payment['status'] == 'AUTHORIZED' and payment['authorizedMinor'] == 1000:
            break
        time.sleep(1)
    else:
        raise RuntimeError('Durable command recovery did not complete after restart')
    replay = request(base, payment_path + '/authorize', {}, {**auth, 'Idempotency-Key': command_key})
    if replay != payment:
        raise RuntimeError('Recovered command replay returned unexpected payment')
    print(f'Verified persisted merchant, {len(after)} migration checksums and durable command recovery after restart')


if __name__ == '__main__':
    main()
