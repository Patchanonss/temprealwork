# 0002. Keep merchant funding invariants within financial-core

Status: accepted for the initial Phase 2 increment

## Context

Refunds compete with other refunds for a captured payment's remaining proceeds. Settlements transfer pending proceeds to available merchant funds. Payouts and post-settlement refunds compete for the same available balance. All three operations must remain correct if a provider response is lost or concurrent requests arrive.

The initial ownership map identifies merchant-management and settlement-operations as future independently deployable services. Implementing them as separate database owners immediately would require a reliable cross-service reservation protocol before the underlying financial workflow exists.

## Decision

Maintain merchant lifecycle and money-movement modules in financial-core for this release. Use the original immutable double-entry journal with a second command source, money_movement. Existing payment command, journal, and event identities remain readable after migration.

A merchant/currency transaction advisory lock serializes available-balance reservations and settlement. Refund allocation additionally locks the captured payment and counts pending as well as completed refunds. The database enforces immutable movement terms, allowed transitions, funding source, refund limits, balanced postings and matching movement accounting.

The Go provider gateway persists transfer results behind request identifiers. Refund and payout operations commit reservations before contacting the provider. A result commits the movement status and journal atomically. A lost response leaves a recoverable pending movement.

Payouts are requested by a merchant and approved or rejected by operations before execution. Approval does not post the journal. A pending or approved payout retains its available-funds reservation until completion, decline or rejection.

## Consequences

Financial writes have one database owner and a compact consistency model. Merchant-management and settlement-operations remain distinct modules with their own API contracts, migration groups and domain models. Future extraction requires retaining the reservation invariants and a durable cross-service command protocol.
