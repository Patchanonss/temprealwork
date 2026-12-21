# Meridian Pay

Shared business language for the payment platform and the teams that operate it.

## Participants

**Merchant** — A business that uses Meridian Pay to collect payments and manage funds.

**Customer** — The person or business making a payment to a merchant.

**Payment provider** — An external processor that handles payment operations for the platform.

## Payments and money movement

**Payment intent** — A merchant's request to collect a specified amount of money from a customer.

**Authorization** — A provider's approval to reserve a specified amount of customer funds.

**Capture** — Collection of all or part of an authorized amount.

**Refund** — Return of all or part of a captured payment to the customer.

**Settlement** — Transfer and accounting of collected funds between a provider and the platform.

**Payout** — Transfer of available merchant funds to a designated beneficiary.

## Financial records

**Ledger account** — A financial record representing a particular classification of funds, obligations or balances.

**Journal entry** — A group of balanced debit and credit postings representing a financial event.

**Reconciliation exception** — A discrepancy between financial records that requires investigation or resolution.

## Merchant lifecycle

**Merchant review** — An operations decision that advances a merchant from application submission to approval, rejection, suspension or reactivation.

**Beneficiary** — A merchant-owned destination designated to receive payouts in a specific currency.

## Funds availability

**Pending payable** — Captured merchant proceeds that have not yet been released by settlement.

**Available payable** — Settled merchant proceeds that can be used for payouts or post-settlement refunds.

**Reservation** — An outstanding claim against available funds for a payout or post-settlement refund that has not reached a terminal outcome.

**Settlement batch** — A group of eligible captured payments whose net proceeds are released together, subject to the batch fee.

**Merchant member** — A user associated with a merchant who can act within that merchant's assigned role.

**Login challenge** — A short-lived credential that can be exchanged once for a merchant session.

**Merchant session** — A revocable, time-limited credential representing an active member of a merchant.

## Financial operations

**Risk assessment** — A payment-level decision that permits, blocks or sends authorization for manual review under a merchant risk policy.

**Chargeback** — A provider-initiated return of captured funds that creates a dispute and associated financial postings.

**Dispute receivable** — The amount owed by a merchant when a chargeback cannot be funded from unreserved available proceeds.

**Provider statement** — A collection of provider-reported financial outcomes for a merchant, currency and period.

**Reconciliation run** — A recorded comparison of provider statement lines against internal posted financial activity.

**Evidence deadline** — The last point at which evidence may be submitted for an open dispute.

## Platform events

**Provider assignment** — The selected provider bound to a payment throughout its financial lifecycle.

**Webhook subscription** — A merchant's registration of an endpoint and the event types it receives.

**Webhook delivery** — The durable attempt to notify a subscription of a particular financial event.

**Delivery lease** — A time-limited claim allowing a worker to attempt delivery and record its outcome.

**Dead delivery** — A delivery whose automatic retry attempts are exhausted and which is eligible for manual replay.
