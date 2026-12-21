# Simulated operational incident catalog

Each case creates real synthetic records on an isolated Meridian Pay stack through the normal gateway. Expected exceptional responses are part of the scenario. The evidence captures observed status, resource identifiers and request IDs for investigation. Complete a case with an evidence-backed explanation, a recovery or mitigation when required, and verification of the relevant financial or access invariants.

## Reproduce

Start the stack using the [Phase 5 runbook](../runbooks/phase5.md), preferably with `LEGACY_MERCHANT_ACCESS=false` and a new `MERIDIAN_LOCAL_STATE`. Run from the repository root.

```sh
python3 scripts/engineering_scenarios.py list
python3 scripts/engineering_scenarios.py seed INC-003 --output .local/incident-003.json
```

Use `seed all` to exercise every case. With Compose, set `NOTIFICATION_TARGET_ORIGIN=http://notification-service:8084` for the simulated webhook receiver. `GATEWAY_URL` and `OPS_SECRET` select the configured environment. Every run creates a uniquely named merchant and revokes its temporary seeding API key. Use the operations portal and issue a new appropriately scoped key to inspect merchant-only data. The evidence bundle contains identifiers and observations without access tokens or webhook signing secrets. Synthetic records remain in the selected database.

## INC-001 — Unknown provider authorization outcome

**Severity** SEV-2 · **Teams** Payments, Integrations, Platform

A merchant reports an HTTP 503 when authorizing a payment. The original idempotency key is available. The provider may have recorded the outcome. The generator submits the `TIMEOUT_ONCE` scenario and records the HTTP error and payment state at observation time. Recovery may complete shortly after the evidence was captured.

Investigate the request ID, command record, provider outcome and retry schedule. Determine whether the merchant can safely retry. Demonstrate that a retry with the original key converges on one authorized payment and that there are no duplicate financial postings. Use `tests/end-to-end/phase1_test.py` as the regression fixture and the [Phase 5 runbook](../runbooks/phase5.md) for recovery details.

## INC-002 — Concurrent partial refunds

**Severity** SEV-2 · **Teams** Money Movement, Payments

Support received two refund requests for 700 minor units each against a 1,000-minor-unit capture. A merchant reported that one request failed despite the original capture being successful. The generator sends both requests concurrently and captures the two HTTP outcomes and remaining pending balance.

Trace refund allocation, the merchant balance, competing commands and journal entries. Determine whether the observed rejection protects refundable funds or indicates a defect. Verify that one refund completed, the other was rejected, the pending balance is 300, and the posted journal remains balanced. Consider an additional post-settlement or concurrent payout scenario.

## INC-003 — Provider statement discrepancies

**Severity** SEV-2 · **Teams** Financial Operations, Reporting, Integrations

A provider statement contains a capture with an incorrect amount and fee, a duplicated reference, and a missing capture. The generator imports this statement through the operations API, leaving its reconciliation exceptions open.

Identify each exception and compare the provider lines with the internal statement and journal. Record an investigation and resolution reason using supported operations endpoints. Verify the reconciliation state and preservation of original posted financial activity. Follow the [Phase 3 runbook](../runbooks/phase3.md) for exception workflows.

## INC-004 — Manual risk review

**Severity** SEV-3 · **Teams** Risk, Payments, Operations

A merchant reports a 409 when attempting authorization after changing its order value to 700 minor units. The configured merchant risk policy sends the authorization to manual review. The evidence includes the payment, assessment and original authorization idempotency key.

Trace the policy decision, reviewer workflow and authorization command boundary. Establish whether the pending review is expected. After a simulated reviewer decision, retry using the original key and verify the resulting payment status. Exercise the rejection path independently when investigating policy behavior.

## INC-005 — Chargeback after payout

**Severity** SEV-2 · **Teams** Disputes, Money Movement, Financial Operations

A merchant received a payout of all settled proceeds from a captured payment. A later 500-minor-unit chargeback creates an open dispute with outstanding merchant debt. The generator leaves the dispute open with its evidence deadline.

Trace the capture, settlement, payout, chargeback and receivable. Verify the debt is represented by balanced postings. Rehearse how a subsequent settlement applies proceeds to debt, or how a successful evidence submission changes the receivable. Verify that the merchant's available proceeds agree with the ledger and that the original payout remains historical.

## INC-006 — Webhook retry exhaustion

**Severity** SEV-2 · **Teams** Notifications, Platform, Merchant Experience

A merchant receives no capture notification even though the payment completed. The generator configures the simulated failing receiver, captures a payment and waits until its delivery reaches `DEAD`. The evidence records the stable event identity, subscription and delivery ID, and attempt count.

Inspect delivery and attempt history, event identity, request outcomes and deadlines. Determine the cause of failed delivery, propose a recovery, and verify the distinction between durable event materialization and external delivery. Use supported retry and disable operations to rehearse the operational workflow. Validate that retries retain the event identity and do not duplicate the financial action.
