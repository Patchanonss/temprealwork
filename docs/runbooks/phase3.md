# Financial operations

## Run the stack

Use `make local` or `make up`. The Java core listens on 8080, the Go provider gateway on 8081, and the Go reporting worker on 8082. Twelve schema migrations apply automatically to a fresh database or an existing local Phase 2 database.

Run all three phases with `make integration`, language tests with `make test`, and direct financial constraints with `make database-test` or `make compose-database-test`.

## Risk review

Operations configure a merchant/currency policy using `PUT /ops/v1/merchants/{merchantId}/risk-policies/{currency}` with `X-Ops-Secret`.

```json
{
  "maxAmountMinor": 100000,
  "reviewAmountMinor": 50000,
  "velocityLimit": 10,
  "windowSeconds": 3600
}
```

The maximum is a hard block. Amounts at or above the review threshold and attempts exceeding the velocity threshold require manual review. Assessments count distinct payment attempts, including those blocked or awaiting review. Each payment retains its original assessment and policy revision. Repeated authorization requests return a 409 review-required error or a 403 blocked error before reaching the processor.

Operations can list assessments, approve or reject a review with a reason, and examine its history. An approved merchant retries authorization using the original idempotency key.

## Chargebacks and disputes

Operations register a simulated provider chargeback at `POST /ops/v1/merchants/{merchantId}/disputes`.

```json
{
  "paymentId": "00000000-0000-0000-0000-000000000001",
  "providerReference": "network-case-1001",
  "amountMinor": 500,
  "reason": "fraud",
  "deadline": "2027-01-01T12:00:00Z"
}
```

Use an actual captured payment UUID and a future evidence deadline. An identical provider reference and request returns the existing case. Outstanding refunds and disputes cannot exceed the captured amount.

| Event | Financial effect |
| --- | --- |
| Chargeback before settlement | Debit merchant pending liability, credit processor receivable |
| Chargeback after settlement | Debit unreserved available liability and any merchant dispute receivable, credit bank cash |
| Settlement with debt | Apply net proceeds toward outstanding dispute receivable, release remaining proceeds |
| Won dispute | Post a compensating reversal to restore proceeds or clear debt |
| Lost dispute | Retain chargeback accounting |

Merchant users attach evidence descriptions and references, submit before the deadline, or accept liability. Operations resolve submitted cases as won or lost. An unsubmitted case can be marked lost after its deadline. The accounting history presents identifiers for both the chargeback and any reversal. The balance API includes `outstandingDisputeDebtMinor`. Spendable available funds are reduced by debt and outstanding reservations.

## Reconciliation

A posted activity reference is a payment ID for captures, movement ID for refunds, payouts and settlements, or dispute accounting ID for chargebacks and reversals.

Fetch an independent simulated provider statement with:

```sh
curl -fsS -X POST 'http://127.0.0.1:8080/ops/v1/merchants/demo_phase2/reconciliation-runs/from-provider?currency=USD&from=2026-12-01T00:00:00Z&to=2027-01-01T00:00:00Z' \
  -H 'X-Ops-Secret: local-ops-secret'
```

Choose a period containing the merchant's actual transactions. Generated statements include attributed captures, refunds and payouts. Other activity types can be included in manually imported statements. Legacy provider records lack the attribution and timestamps needed for generated statements.

Operations may import JSON lines via `POST /ops/v1/merchants/{merchantId}/reconciliation-runs`, specifying a provider reference, currency, from and to, an optional activity type scope, and lines with a unique line ID, type, reference, amountMinor and feeMinor. Identical imports return the same run. Differing content under an existing provider reference returns 409.

Exceptions include unknown references, duplicate references, amount or fee mismatches, and missing provider records. Investigate an exception, resolve with a reason and optional existing correction journal ID, and inspect the audit history. A run becomes RESOLVED when all its exceptions have been addressed. Original imported records remain available for inspection.

## Reporting

With a merchant token from the Phase 2 onboarding workflow, request a JSON statement:

```sh
curl -fsS 'http://127.0.0.1:8080/v1/merchants/demo_phase2/reports/statement?currency=USD&from=2026-12-01T00:00:00Z&to=2027-01-01T00:00:00Z' \
  -H "Authorization: Bearer $token"
```

The response contains posted activity, totals by type, opening and closing posted balances, and a cursor when more rows are available. The period includes its start and excludes its end, up to 366 days. Opening and closing balances reflect posted account balances.

Use the Go worker for CSV:

```sh
curl -fsS 'http://127.0.0.1:8082/v1/merchants/demo_phase2/reports/statement.csv?currency=USD&from=2026-12-01T00:00:00Z&to=2027-01-01T00:00:00Z' \
  -H "Authorization: Bearer $token" -o statement.csv
```

The worker forwards the caller's credential to the core and returns a complete export of up to 10,000 rows. Larger periods need to be split. The operations dashboard at `GET /ops/v1/merchants/{merchantId}/reports/dashboard?currency=USD` summarizes current balance, risk reviews, disputes, overdue evidence, reconciliation exceptions and pending movements.
