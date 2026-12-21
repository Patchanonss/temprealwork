# 0003. Record chargeback debt and reconcile immutable posted activity

Status accepted for the Phase 3 increment.

## Context

A chargeback may arrive after merchant proceeds have been paid out or reserved. A refund and a dispute can also compete for the same captured amount before settlement. Provider statements are independent of the financial database and can contain missing, duplicate, unfamiliar or mismatched lines.

## Decision

Dispute opening allocates the captured amount under the existing merchant/currency and payment locks. Before settlement the chargeback reduces pending merchant proceeds and processor receivables. After settlement it reduces spendable merchant funds and records any shortfall as merchant dispute receivable. Existing payout reservations are retained. The next settlement collects outstanding dispute debt from its proceeds before releasing available funds.

Winning a dispute creates a separate balanced reversal journal. If debt has already been recovered, the reversal returns those recovered funds to the merchant's available payable. Losing or accepting liability retains the original chargeback posting.

All posted capture, movement and dispute journals appear in the financial activity view. Provider statements are imported as immutable source lines and matched using activity type and reference. The import records duplicate, missing, unknown, amount and fee exceptions. Operators investigate and resolve exceptions with a reason, optionally linking an existing corrective journal. Resolution records do not directly change monetary amounts.

Risk policies are evaluated before the authorization command is inserted. An assessment persists even when authorization is blocked or awaits manual review. The merchant can retry after approval without duplicating a provider command.

## Consequences

Financial consistency continues to rely on the shared core database. The provider gateway independently exports attributable persisted capture, refund and payout outcomes, while a Go reporting worker obtains authorized statements from the core and produces bounded CSV exports. Older provider records remain usable for retries but lack attribution and timestamps for generated provider statements.
