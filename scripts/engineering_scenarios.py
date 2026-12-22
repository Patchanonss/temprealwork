#!/usr/bin/env python3
"""Seed reproducible engineering incidents through Meridian's public gateway."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import time
import urllib.error
import urllib.request
import uuid


class ScenarioError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise ScenarioError(message)


def identifier():
    return uuid.uuid4().hex


class Incident:
    def __init__(self, gateway, receiver_origin, case):
        self.gateway = gateway.rstrip('/')
        self.receiver_origin = receiver_origin.rstrip('/')
        self.case = case
        self.merchant = 'inc_' + identifier()
        self.ops_path = '/ops/v1/merchants/' + self.merchant
        self.path = '/v1/merchants/' + self.merchant
        self.ops_headers = {'X-Ops-Secret': os.getenv('OPS_SECRET', 'local-ops-secret')}
        self.auth = {}
        self.key_id = None
        self.requests = []

    def request(self, method, path, expected, body=None, *, ops=False, command=None):
        request_id = identifier()
        trace_id = identifier()
        span_id = identifier()[:16]
        traceparent = f'00-{trace_id}-{span_id}-01'
        headers = {**(self.ops_headers if ops else self.auth), 'X-Request-Id': request_id,
                   'traceparent': traceparent, 'Accept': 'application/json'}
        if command:
            headers['Idempotency-Key'] = command
        data = None
        if body is not None:
            headers['Content-Type'] = 'application/json'
            data = json.dumps(body).encode()
        request = urllib.request.Request(self.gateway + path, method=method, data=data, headers=headers)
        started_at = datetime.now(timezone.utc).isoformat()
        started = time.monotonic()
        try:
            response = urllib.request.urlopen(request, timeout=15)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            status = response.status
            received_id = response.headers.get('X-Request-Id')
            received_tp = response.headers.get('traceparent')
            self.requests.append({'startedAt': started_at, 'method': method, 'path': path, 'status': status,
                                  'requestId': received_id, 'traceparent': received_tp,
                                  'elapsedMs': round((time.monotonic() - started) * 1000, 2)})
            require(received_id == request_id, f'Request correlation failed: {request_id}')
            require(received_tp is not None and received_tp.startswith(f'00-{trace_id}-'),
                    f'W3C traceparent correlation failed: sent {traceparent}, got {received_tp}')
            allowed = (expected,) if isinstance(expected, int) else expected
            require(status in allowed, f'{method} {path}: HTTP {status}, expected {allowed}; request {request_id}')
            raw = response.read()
            return status, json.loads(raw) if raw else None

    def ops(self, method, path, expected, body=None, command=None):
        return self.request(method, path, expected, body, ops=True, command=command)[1]

    def merchant_request(self, method, path, expected, body=None, command=None):
        return self.request(method, path, expected, body, command=command)[1]

    def initialize(self):
        self.ops('POST', '/ops/v1/merchants', 201, {'merchantId': self.merchant,
                 'legalName': 'Synthetic Incident ' + self.case, 'country': 'US'})
        for action in ('submit', 'approve'):
            self.ops('POST', self.ops_path + '/' + action, 200, {})
        key = self.ops('POST', self.ops_path + '/api-keys', 201, {'name': 'incident-seed', 'role': 'ADMIN'})
        self.key_id = key['id']
        self.auth = {'Authorization': 'Bearer ' + key['token']}

    def close(self):
        if self.key_id:
            self.ops('DELETE', self.ops_path + '/api-keys/' + self.key_id, 204)
            self.auth = {}

    def payment(self, amount=1000, scenario='APPROVE'):
        return self.merchant_request('POST', self.path + '/payments', 201,
                                     {'amountMinor': amount, 'currency': 'USD', 'scenario': scenario}, identifier())

    def capture(self, amount=1000):
        payment = self.payment(amount)
        path = self.path + '/payments/' + payment['id']
        self.merchant_request('POST', path + '/authorize', 200, {}, identifier())
        return self.merchant_request('POST', path + '/capture', 200, {'amountMinor': amount}, identifier())

    def balances(self):
        return self.merchant_request('GET', self.path + '/balances/USD', 200)

    def evidence(self, observation):
        return {'case': self.case, 'merchantId': self.merchant, 'recordedAt': datetime.now(timezone.utc).isoformat(),
                'observation': observation, 'requests': sorted(self.requests, key=lambda request: request['startedAt'])}


def unknown_authorization(incident):
    payment = incident.payment(scenario='TIMEOUT_ONCE')
    path = incident.path + '/payments/' + payment['id']
    command = identifier()
    error = incident.merchant_request('POST', path + '/authorize', 503, {}, command)
    require(error['code'] == 'provider_unavailable', 'Expected unknown provider outcome')
    current = incident.merchant_request('GET', path, 200)
    return {'paymentId': payment['id'], 'idempotencyKey': command, 'authorizationHttpStatus': 503,
            'errorCode': error['code'], 'paymentStatusAtObservation': current['status'],
            'authorizedMinorAtObservation': current['authorizedMinor']}


def concurrent_refunds(incident):
    payment = incident.capture()
    path = incident.path + '/payments/' + payment['id'] + '/refunds'
    keys = [identifier(), identifier()]
    with ThreadPoolExecutor(max_workers=2) as pool:
        outcomes = list(pool.map(lambda key: incident.request('POST', path, (200, 409),
                                 {'amountMinor': 700}, command=key), keys))
    require(sorted(status for status, _ in outcomes) == [200, 409], 'Concurrent refund limit was violated')
    balance = incident.balances()
    require(balance['pendingMinor'] == 300, 'Unexpected balance after concurrent refunds')
    return {'paymentId': payment['id'], 'requestedMinor': 700, 'captureMinor': 1000,
            'refundRequests': [{'idempotencyKey': key, 'httpStatus': status,
                                'reference': result.get('id'), 'errorCode': result.get('code')}
                               for key, (status, result) in zip(keys, outcomes)],
            'pendingMinor': balance['pendingMinor']}


def reconciliation_exception(incident):
    first = incident.capture(1000)
    second = incident.capture(2000)
    now = datetime.now(timezone.utc)
    body = {'providerReference': identifier(), 'currency': 'USD',
            'from': (now - timedelta(days=1)).isoformat(), 'to': (now + timedelta(days=1)).isoformat(),
            'lines': [{'lineId': 'capture-1', 'type': 'CAPTURE', 'reference': first['id'], 'amountMinor': 999, 'feeMinor': 2},
                      {'lineId': 'duplicate', 'type': 'CAPTURE', 'reference': first['id'], 'amountMinor': 1000, 'feeMinor': 0}]}
    path = incident.ops_path + '/reconciliation-runs'
    run = incident.ops('POST', path, 201, body)
    issues = incident.ops('GET', path + '/' + run['id'] + '/exceptions', 200)
    types = {item['type'] for item in issues}
    require({'AMOUNT_MISMATCH', 'FEE_MISMATCH', 'DUPLICATE_REFERENCE', 'MISSING_PROVIDER'}.issubset(types),
            'Expected reconciliation exceptions were not created')
    return {'runId': run['id'], 'status': run['status'], 'providerReference': body['providerReference'],
            'paymentIds': [first['id'], second['id']],
            'exceptions': [{'id': issue['id'], 'type': issue['type'], 'status': issue['status']} for issue in issues]}


def risk_review(incident):
    incident.ops('PUT', incident.ops_path + '/risk-policies/USD', 200,
                 {'maxAmountMinor': 2000, 'reviewAmountMinor': 500, 'velocityLimit': 10, 'windowSeconds': 3600})
    payment = incident.payment(700)
    key = identifier()
    failure = incident.merchant_request('POST', incident.path + '/payments/' + payment['id'] + '/authorize', 409, {}, key)
    require(failure['code'] == 'risk_review_required', 'Expected manual risk review')
    assessments = incident.ops('GET', incident.ops_path + '/risk-assessments', 200)
    review = next(item for item in assessments if item['paymentId'] == payment['id'])
    return {'paymentId': payment['id'], 'assessmentId': review['id'], 'status': review['status'],
            'idempotencyKey': key, 'errorCode': failure['code'], 'amountMinor': 700}


def dispute_debt(incident):
    payment = incident.capture()
    incident.ops('POST', incident.ops_path + '/settlements', 200,
                 {'currency': 'USD', 'paymentIds': [payment['id']], 'feeMinor': 0}, identifier())
    beneficiary = incident.merchant_request('POST', incident.path + '/beneficiaries', 201,
                 {'name': 'Synthetic bank', 'bankReference': 'simulated-bank', 'currency': 'USD'}, identifier())
    payout = incident.merchant_request('POST', incident.path + '/payouts', 201,
                 {'beneficiaryId': beneficiary['id'], 'amountMinor': 1000}, identifier())
    for action in ('approve', 'execute'):
        incident.ops('POST', incident.ops_path + '/payouts/' + payout['id'] + '/' + action, 200, {})
    dispute = incident.ops('POST', incident.ops_path + '/disputes', 201,
                {'paymentId': payment['id'], 'providerReference': identifier(), 'amountMinor': 500, 'reason': 'fraud',
                 'deadline': (datetime.now(timezone.utc) + timedelta(days=7)).isoformat()})
    balance = incident.balances()
    require(balance['outstandingDisputeDebtMinor'] == 500, 'Expected chargeback receivable')
    return {'paymentId': payment['id'], 'payoutId': payout['id'], 'disputeId': dispute['id'],
            'status': dispute['status'], 'outstandingDisputeDebtMinor': balance['outstandingDisputeDebtMinor']}


def dead_webhook(incident):
    subscription = incident.merchant_request('POST', incident.path + '/webhook-subscriptions', 201,
                   {'name': 'Incident receiver', 'url': incident.receiver_origin + '/simulator/webhooks/' + incident.merchant + '/fail',
                    'eventTypes': ['payment.captured']})
    payment = incident.capture()
    path = incident.path + '/webhook-subscriptions/' + subscription['id'] + '/deliveries'
    deadline = time.monotonic() + 75
    while time.monotonic() < deadline:
        deliveries = incident.merchant_request('GET', path, 200)
        if deliveries and deliveries[0]['status'] == 'DEAD':
            delivery = deliveries[0]
            return {'paymentId': payment['id'], 'subscriptionId': subscription['id'], 'deliveryId': delivery['id'],
                    'eventId': delivery['eventId'], 'status': delivery['status'], 'attemptCount': delivery['attemptCount']}
        time.sleep(1)
    raise ScenarioError('Webhook delivery did not reach DEAD within the observation window')


def multi_capture_trace(incident):
    v2_base = '/v2/merchants/' + incident.merchant + '/payments'
    payment = incident.merchant_request('POST', v2_base, 201,
                                        {'amountMinor': 1500, 'currency': 'USD', 'scenario': 'APPROVE', 'captureMode': 'MULTIPLE'},
                                        identifier())
    v2_path = v2_base + '/' + payment['id']
    incident.merchant_request('POST', v2_path + '/authorize', 200, {}, identifier())
    first = incident.merchant_request('POST', v2_path + '/capture', 200,
                                      {'amountMinor': 600, 'finalCapture': False}, identifier())
    second = incident.merchant_request('POST', v2_path + '/capture', 200,
                                       {'amountMinor': 400, 'finalCapture': True}, identifier())
    require(second['capturedMinor'] == 1000, 'Expected cumulative multi-capture total of 1000')
    v2_payment = incident.merchant_request('GET', v2_path, 200)
    return {'paymentId': payment['id'], 'firstCapturedMinor': first['capturedMinor'],
            'finalCapturedMinor': v2_payment['capturedMinor'], 'status': v2_payment['status']}


def operational_health_snapshot(incident):
    health = incident.ops('GET', '/ops/v1/operational-health', 200)
    require('oldestPendingAgeSeconds' in health, 'Missing oldestPendingAgeSeconds in operational health (OPS-701)')
    metrics_req = urllib.request.Request(incident.gateway + '/metrics', headers={'Accept': 'text/plain'})
    with urllib.request.urlopen(metrics_req, timeout=10) as resp:
        metrics_body = resp.read().decode('utf-8')
        require(resp.status == 200 and 'meridian_service_info{service="merchant-gateway"} 1' in metrics_body,
                'Gateway /metrics endpoint missing meridian_service_info')
    return {'status': health['status'], 'migrationCount': len(health.get('migrations', [])),
            'queues': health.get('queues', {}), 'oldestPendingAgeSeconds': health.get('oldestPendingAgeSeconds', {})}


CASES = {
    'INC-001': ('Unknown provider authorization outcome', unknown_authorization),
    'INC-002': ('Concurrent partial refunds', concurrent_refunds),
    'INC-003': ('Provider statement discrepancies', reconciliation_exception),
    'INC-004': ('Manual risk review', risk_review),
    'INC-005': ('Chargeback after payout', dispute_debt),
    'INC-006': ('Webhook retry exhaustion', dead_webhook),
    'INC-007': ('Cross-service multi-capture and W3C traceparent correlation', multi_capture_trace),
    'INC-008': ('Operational health queue-age and Prometheus metrics snapshot', operational_health_snapshot),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gateway', default=os.getenv('GATEWAY_URL', 'http://127.0.0.1:8083'))
    parser.add_argument('--receiver-origin', default=os.getenv('NOTIFICATION_TARGET_ORIGIN', 'http://127.0.0.1:8084'))
    subcommands = parser.add_subparsers(dest='action', required=True)
    subcommands.add_parser('list', help='List available incident cases')
    seed = subcommands.add_parser('seed', help='Create synthetic records and write an incident evidence bundle')
    seed.add_argument('case', choices=[*CASES, 'all'])
    seed.add_argument('--output', type=Path, help='Write JSON evidence to a new file')
    args = parser.parse_args()
    if args.action == 'list':
        for case, (title, _) in CASES.items():
            print(f'{case}  {title}')
        return
    if args.output and args.output.exists():
        parser.error(f'Output already exists: {args.output}')
    evidence = []
    for case in CASES if args.case == 'all' else [args.case]:
        incident = Incident(args.gateway, args.receiver_origin, case)
        try:
            incident.initialize()
            observation = CASES[case][1](incident)
        finally:
            incident.close()
        evidence.append(incident.evidence(observation))
    payload = json.dumps(evidence, indent=2) + '\n'
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open('x') as output:
            output.write(payload)
        print(f'Wrote {len(evidence)} incident evidence bundle(s) to {args.output}')
    else:
        print(payload, end='')


if __name__ == '__main__':
    main()
