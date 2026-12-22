# ADR 0006: `settlement-operations` Extraction, Fee Engine, Reserves and Adjustment Journals

- **Status:** Accepted
- **Date:** 2026-12-22

## Context

In Phase 7, `merchant-management` and `risk-engine` were extracted into standalone services with isolated PostgreSQL databases and Kafka outbox relays. Post-capture financial operations—settlement fee schedules, rolling reserves, manual holds, scheduled batch execution, payout approval governance, dispute deadline queues, representment checklists, reconciliation fee mismatch tracking, and compensating adjustment journals—needed their own owning service (`settlement-operations`) and operational double-entry ledger without breaking immutable `financial-core` migrations (`V001`–`V015`) or existing Phase 1–7 workflows.

## Decision

1. **Standalone `services/settlement-operations` (port `8087`, DB `meridian_settlements`):**
   - Owns its own numbered SQL migrations (`V001`–`V004`) registered in `io.meridian.settlement.persistence.SchemaMigrator`.
   - Enforces balanced double-entry arithmetic and strict immutability directly in PostgreSQL via deferred constraint trigger (`settlement_journal_balance_check`) and immutability triggers preventing `UPDATE`/`DELETE` on `settlement_journal_entry` and `settlement_journal_posting`.
   - Maintains its own transactional outbox (`settlement_outbox`) publishing to `meridian.settlement.events.v1` (+ `.retry` / `.dlt`) partitioned by `merchantId`.

2. **Cross-Service Capture & Event Sync (Expand-and-Contract):**
   - `settlement-operations` ingests captured payments idempotently via both:
     - Kafka `meridian.payment.events.v1` consumer (`PaymentEventConsumer`, deduplicated by `kafka_consumed_event`), and
     - Internal durable command endpoint `POST /internal/v1/settlements/sync-capture` (`X-Internal-Secret`).
   - `financial-core` invokes `SettlementClient.syncCapture(...)` as a non-blocking post-commit hook when a payment capture completes so even single-machine native stacks (`KAFKA_ENABLED=false`) keep `settlement-operations` projections synchronized.
   - Existing Phase 1–7 movement/dispute/reconciliation endpoints in `financial-core` remain intact for backward compatibility while all Phase 8 operational capabilities route exclusively through `merchant-gateway` → `settlement-operations`.

3. **5-Bucket Merchant Balance & Exact Minor-Unit Arithmetic:**
   - Operational balances track `pendingMinor`, `availableMinor`, `reservedMinor`, `heldMinor`, and `outstandingDisputeDebtMinor` using `BigInteger` aggregation over immutable `settlement_journal_posting` lines.
   - Fee calculations use exact integer half-up rounding (`(amount * bps + 5_000) / 10_000`) with volume-tier selection and explicit interchange/processing/fixed minor-unit breakdowns.

4. **Governance & 4-Eyes Workflows:**
   - **Payout Governance (`FUND-203`):** Configurable `autoApproveThresholdMinor` and `fourEyesThresholdMinor`; every state transition writes an append-only `payout_audit` row. Above the 4-eyes threshold, database `CHECK` and service logic enforce `requested_by <> approved_by`.
   - **Adjustment Journals (`REC-404`):** Provider fee mismatch exceptions store `expectedFeeMinor`, `actualFeeMinor`, and `feeDeltaMinor`. Compensating adjustment journals require 4-eyes peer approval (`requested_by <> approved_by`) before atomically posting balanced debit/credit entries linked to the exception.

5. **Concurrency Control:**
   - Per-`(merchantId, currency)` PostgreSQL transaction-scoped advisory locks (`pg_advisory_xact_lock`) serialize balance checks, rolling reserve allocations/releases, manual holds, refund allocation calculations, settlement batch runs, and payout approvals/executions so concurrent payouts and refunds cannot double-spend `availableMinor`.

## Consequences

- **Positive:** All 4 planned Java services (`financial-core`, `merchant-management`, `risk-engine`, `settlement-operations`) are now independent deployables with isolated databases and explicit contracts.
- **Trade-offs:** Operators run 8 services total (4 Java + 4 Go) plus 4 PostgreSQL databases and Kafka in Compose.
