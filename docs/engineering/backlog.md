# Engineering simulation backlog

These local tickets describe proposed work and review exercises. They are available for independent agent runs. Priorities and team names are fictional planning metadata. Use an isolated development database for scenarios that create financial records. The existing contracts and tests establish current behavior.

## PAY-101 — Search payments by creation period

**Priority** P2 · **Team** Payments · **Type** Feature

A merchant with many payments needs to narrow the payment list to a time window. Add bounded `from` and `to` filters to the merchant payment list, including pagination or a documented limit. Start with `financial-core` payment controller and persistence, then update `contracts/openapi/financial-core.yaml` and portal consumers.

Acceptance requires inclusive/exclusive boundaries to be documented and tested, stable ordering for equal timestamps, validation of malformed ranges, and merchant isolation. Existing unfiltered requests must remain compatible.

## PAY-102 — Review command recovery concurrency

**Priority** P1 · **Team** Payments · **Type** Review exercise · **Commit** `7f4e99d`

Review the payment foundation and subsequent changes through HEAD, focusing on `application/CommandRecovery.java`, `application/PaymentService.java`, and `persistence/FinancialStore.java`. Trace simultaneous retry, callback, and worker recovery for one capture. Produce findings with evidence and propose targeted concurrent tests. Verify whether the command identity, single journal entry, and immutable provider outcome remain protected. A review can conclude with no findings if supported by evidence.

## PAY-103 — Expire stale authorizations

**Priority** P2 · **Team** Payments and Integrations · **Type** Feature

Introduce an explicit expiry policy for authorized payments and a simulated provider outcome. Start in `domain/Payment.java`, `application/PaymentService.java`, and `services/provider-gateway`. Define retry behavior when capture races expiry, preserve pinned provider assignment, and add a forward migration and contract changes. Acceptance covers expiry, concurrent capture, idempotent replay, and historical authorized records.

## FUND-201 — Refund allocation visibility

**Priority** P2 · **Team** Money Movement · **Type** Feature

Operations needs to explain how a refund affects pending and available proceeds. Extend the existing refund response or add an authorized detail endpoint in `financial-core/movement` and `contracts/openapi/money-movement.yaml`. Acceptance covers pre- and post-settlement refunds, partial amounts, retry identity, and no exposure across merchants. Reconcile displayed allocation with journal postings.

## FUND-202 — Concurrent payout and refund investigation

**Priority** P1 · **Team** Money Movement · **Type** Investigation

Create a reproducible test where a payout and a post-settlement refund compete for the same available funds. Use `financial-core/movement/MovementService.java` and `tests/end-to-end/phase2_test.py` as starting points. Establish expected outcomes, verify reservations and balanced journals, and document any defect with evidence. Both commands must not consume the same funds.

## FUND-203 — Payout approval history

**Priority** P2 · **Team** Money Movement and Operations · **Type** Feature

Operations needs an audit trail showing payout approval and rejection decisions. Extend `financial-core/movement` and its contract with a merchant-scoped history view. Acceptance covers authorized access, ordered decision records, repeat requests, and existing payout records. Payout reservation and execution behavior must remain intact.

## ID-301 — Member session listing

**Priority** P2 · **Team** Identity · **Type** Feature

Administrators need to identify active merchant sessions before revoking access. Build a scoped listing using `financial-core/identity` and `contracts/openapi/merchant-identity.yaml`. Return metadata without credentials. Verify role restrictions, expiry and revocation, cross-merchant isolation, and compatibility with existing session creation.

## ONB-302 — Country-specific onboarding requirements

**Priority** P2 · **Team** Merchant Experience · **Type** Feature

Merchant onboarding currently models profile review. Add configurable simulated country requirements to `financial-core/merchant`, expose missing requirements through `contracts/openapi/merchant-management.yaml`, and surface them in `apps/operations-portal`. Exercise submission, approval, old profiles, and invalid country configurations without changing established access checks.

## RISK-401 — Explain velocity assessments

**Priority** P2 · **Team** Risk · **Type** Feature

Reviewers need enough context to understand a velocity review. Extend the assessment representation in `financial-core/risk` and `contracts/openapi/risk.yaml` with relevant aggregate counts and window boundaries. Cover exact threshold and window boundary behavior, merchant isolation, and historical assessments without leaking individual customer information.

## DSP-402 — Dispute deadline queue

**Priority** P2 · **Team** Disputes · **Type** Feature

Operations needs to find open disputes approaching evidence deadlines. Add a bounded, ordered filter in `financial-core/dispute` and `contracts/openapi/disputes.yaml`, with an operations portal view. Verify timezone handling, past deadlines, equal deadlines, authorization, and stable pagination. Resolving a dispute must retain its accounting and audit history.

## REC-403 — Review statement exception handling

**Priority** P1 · **Team** Financial Operations · **Type** Review exercise · **Commit** `e557839`

Review `financial-core/reconciliation`, `contracts/openapi/reconciliation.yaml`, and `tests/end-to-end/phase3_test.py`. Trace duplicated references, mismatched amounts, missing provider lines, and replay of the same provider statement. Report evidence-backed findings and identify missing regression cases. Preserve source scope, immutable posted journals, and merchant isolation.

## REC-404 — Provider fee exception detail

**Priority** P2 · **Team** Financial Operations · **Type** Feature

Give operators enough detail to investigate a fee mismatch on an imported statement. Extend reconciliation exception detail and its API contract with expected and reported amounts where available. Cover missing values, resolved exceptions, replay, and source scoping. The display must not silently adjust financial postings.

## REP-405 — Paginated statement export

**Priority** P1 · **Team** Reporting · **Type** Feature

The reporting worker retrieves a bounded statement from financial-core. Extend `services/reporting-worker` and `financial-core/reporting` to export all pages within an explicit resource limit. Cover page boundaries, deterministic ordering, tenant authorization, upstream failure before response completion, and consistent CSV headers. Document the limit in `contracts/openapi/reporting.yaml`.

## INT-501 — Provider routing audit history

**Priority** P2 · **Team** Integrations · **Type** Feature

Operators need to understand when a merchant's currency route changed. Add a route change history to `financial-core/routing` and `contracts/openapi/provider-routing.yaml`. Verify actor-independent simulated audit metadata, repeat changes, currency isolation, and that existing payments and refunds retain their original provider assignment.

## NTF-502 — Webhook delivery filtering

**Priority** P2 · **Team** Notifications · **Type** Feature

Merchants need to find dead deliveries without scanning the whole history. Add status and bounded time filters to `financial-core/notification` and `contracts/openapi/webhooks.yaml`, then integrate with the merchant portal. Cover tenant isolation, disabled subscriptions, ordering and pagination, and unchanged retry and lease semantics.

## NTF-503 — Review lease recovery

**Priority** P1 · **Team** Notifications · **Type** Review exercise · **Commit** `681e294`

Trace claims, lease expiry, acknowledgement, dead-letter retry, and subscription disablement across `financial-core/notification` and `services/notification-service`. Examine simultaneous workers and delayed acknowledgements. Produce evidence-backed findings and test proposals for stable event identity and stale lease rejection.

## UI-601 — Operations investigation links

**Priority** P3 · **Team** Merchant Experience · **Type** Feature

An operator viewing a reconciliation exception should be able to open the relevant payment when a payment reference is available. Implement navigation in `apps/operations-portal` using the existing API and route conventions. Verify missing or unfamiliar references, permissions, loading and error states, and keyboard navigation.

## OPS-701 — Queue age in operational health

**Priority** P2 · **Team** Platform · **Type** Feature

Queue counts alone do not reveal how long work has been pending. Extend `financial-core/operations/OperationalController.java` and `contracts/openapi/operations-health.yaml` with oldest pending ages for supported durable queues. Verify empty queues, timestamps, authenticated access, and compatibility with existing consumers. Avoid exposing merchant data in the aggregate response.

## OPS-702 — Restore rehearsal automation

**Priority** P2 · **Team** Platform · **Type** Feature

The Phase 5 runbook describes a coordinated native backup and restore rehearsal. Add an explicit local rehearsal command that operates on caller-selected disposable state directories and verifies migration history, a known merchant and balanced financial constraints after restore. See `scripts/local_stack.py` and `docs/runbooks/phase5.md`. Preserve source data and verify provider snapshot and database state are restored together.

## OPS-703 — Review operational readiness

**Priority** P2 · **Team** Platform · **Type** Review exercise · **Commit** `8271cf6`

Review `/ready`, request correlation, migration validation, and restart checks in `financial-core/operations`, `persistence/SchemaMigrator.java`, `services/merchant-gateway`, and `scripts/verify_restart.py`. Assess dependency failure, startup and concurrent requests. Record reproducible observations and targeted test proposals, including whether request logs expose sensitive values.
