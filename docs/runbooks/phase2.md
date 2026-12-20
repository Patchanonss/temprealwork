# Merchant lifecycle and money movement

## Run

Use `make up` for Docker Compose or `make local` for native Java, Go and PostgreSQL. The Phase 2 migrations apply automatically to an existing Phase 1 database. The provider simulator upgrades previous state snapshots by recovering captured amounts from their original completed capture commands.

Use `make integration` to run the Phase 1 and Phase 2 black-box suites. Native database constraint fixtures run through `make database-test`; use `make compose-database-test` with containers.

## Access model

Operations endpoints use `X-Ops-Secret`, configured by `OPS_SECRET`. In the local simulator its default is `local-ops-secret`.

A merchant must be created, submitted for review and approved before issuing a key or inviting a member. Keys are cryptographically random and stored only as hashes. The displayed token is returned once when issued. A key can be revoked, and suspending a merchant prevents new merchant requests.

| Role | Permissions |
| --- | --- |
| ADMIN | Read, payment, refund, beneficiary and payout requests |
| PAYMENTS | Read, payment and refund requests |
| READ_ONLY | Read merchant resources |

The native and Compose launchers enable the Phase 1 compatibility option `LEGACY_MERCHANT_ACCESS=true`. It allows only old payment endpoints for unregistered merchant IDs and only when no API key was supplied. Registered merchants always require their own key or a member session. A directly launched financial-core instance defaults to compatibility disabled. Use `LEGACY_MERCHANT_ACCESS=false` to exercise strict onboarding.

## Merchant onboarding

```sh
base=http://127.0.0.1:8080
ops_secret=local-ops-secret
merchant=demo_phase2

curl -fsS -X POST "$base/ops/v1/merchants" \
  -H "X-Ops-Secret: $ops_secret" -H 'Content-Type: application/json' \
  -d '{"merchantId":"demo_phase2","legalName":"Demo Business","country":"US"}'

curl -fsS -X POST "$base/ops/v1/merchants/$merchant/submit" -H "X-Ops-Secret: $ops_secret"
curl -fsS -X POST "$base/ops/v1/merchants/$merchant/approve" -H "X-Ops-Secret: $ops_secret"

token=$(curl -fsS -X POST "$base/ops/v1/merchants/$merchant/api-keys" \
  -H "X-Ops-Secret: $ops_secret" -H 'Content-Type: application/json' \
  -d '{"name":"demo-admin","role":"ADMIN"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')
```

Use the token as `Authorization: Bearer $token` for the merchant API.

## Capture, refund and settle

Create and capture a 10.00 USD payment. Refund 2.00 USD before settlement. The pending balance becomes 8.00 USD.

```sh
payments="$base/v1/merchants/$merchant/payments"
id=$(curl -fsS -X POST "$payments" -H "Authorization: Bearer $token" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: p2-create' \
  -d '{"amountMinor":1000,"currency":"USD"}' | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')

curl -fsS -X POST "$payments/$id/authorize" -H "Authorization: Bearer $token" -H 'Idempotency-Key: p2-auth'
curl -fsS -X POST "$payments/$id/capture" -H "Authorization: Bearer $token" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: p2-capture' -d '{"amountMinor":1000}'
curl -fsS -X POST "$payments/$id/refunds" -H "Authorization: Bearer $token" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: p2-refund' -d '{"amountMinor":200}'

curl -fsS -X POST "$base/ops/v1/merchants/$merchant/settlements" \
  -H "X-Ops-Secret: $ops_secret" -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: p2-settle' -d "{\"currency\":\"USD\",\"paymentIds\":[\"$id\"],\"feeMinor\":30}"

curl -fsS "$base/v1/merchants/$merchant/balances/USD" -H "Authorization: Bearer $token"
```

Available balance is 770 minor units after the 30-unit fee. Settlement requires distinct captured payment IDs of the same merchant and currency, with no pending refunds. A payment can be settled once. The configured `SETTLEMENT_DELAY_SECONDS` controls eligibility and defaults to zero in the simulator.

## Request and execute a payout

```sh
merchant_api="$base/v1/merchants/$merchant"
beneficiary=$(curl -fsS -X POST "$merchant_api/beneficiaries" -H "Authorization: Bearer $token" \
  -H 'Idempotency-Key: p2-beneficiary' -H 'Content-Type: application/json' \
  -d '{"name":"Demo bank","bankReference":"SIM-001","currency":"USD"}' |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')

payout=$(curl -fsS -X POST "$merchant_api/payouts" -H "Authorization: Bearer $token" \
  -H 'Idempotency-Key: p2-payout' -H 'Content-Type: application/json' \
  -d "{\"beneficiaryId\":\"$beneficiary\",\"amountMinor\":500}" |
  python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')

curl -fsS -X POST "$base/ops/v1/merchants/$merchant/payouts/$payout/approve" -H "X-Ops-Secret: $ops_secret"
curl -fsS -X POST "$base/ops/v1/merchants/$merchant/payouts/$payout/execute" -H "X-Ops-Secret: $ops_secret"
curl -fsS "$merchant_api/movements/$payout/journal" -H "Authorization: Bearer $token"
```

Payout requests reserve available funds immediately. A request can be rejected before execution, releasing the reservation. A successful payout posts a debit to merchant available liability and a credit to bank cash. A payout timeout leaves the reservation in place and recovery retries the same provider movement ID.

## Balance and posting rules

| Workflow | Debit | Credit |
| --- | --- | --- |
| Capture | Processor receivable | Merchant pending payable |
| Refund before settlement | Merchant pending payable | Processor receivable |
| Settlement collection | Bank cash | Processor receivable |
| Settlement allocation | Merchant pending payable | Merchant available payable and fee revenue |
| Refund after settlement | Merchant available payable | Bank cash |
| Payout | Merchant available payable | Bank cash |

`pendingMinor` is the posted pending liability. `availableMinor` is posted available liability less outstanding available-funds reservations. `reservedMinor` is the total of requested, approved and pending movements holding available funds. A refund accepted before settlement reduces refundable capacity immediately; it reduces the posted pending liability after provider success.

## Investigate unresolved movements

```sql
SELECT id,merchant_id,type,status,currency,amount_minor,attempt_count,next_attempt_at
FROM money_movement
WHERE status='PENDING'
ORDER BY next_attempt_at;

SELECT movement_id,event_type,created_at
FROM movement_event ORDER BY created_at DESC LIMIT 20;
```

The processor supports APPROVE, DECLINE and TIMEOUT_ONCE scenarios for refunds and payouts. The timeout scenario durably records the outcome before returning a simulated failure. Retry the same refund request with the same key or reissue the same payout execution. Automatic recovery also claims pending movements after their next attempt time.

## Member access

Operations can invite a user by calling `POST /ops/v1/merchants/{merchantId}/members` with an email address, display name and role. The simulation returns a one-use challenge token; in a later notification phase this credential can be delivered through an email adapter.

Exchange the challenge through `POST /v1/auth/sessions` with `challengeToken`. The resulting merchant-bound bearer session expires after `SESSION_TTL_SECONDS` (default 3600). Challenges expire after `CHALLENGE_TTL_SECONDS` (default 600). Operations can issue replacement invite or login challenges. Reissuing a challenge revokes unused challenges of the same purpose.

Member role changes are read from the current membership for each request. Revoking a member invalidates their challenges and sessions. `DELETE /v1/auth/sessions/current` revokes the caller's session. Only credential hashes are stored. Member invitations, activation, role changes and revocation have audit records.
