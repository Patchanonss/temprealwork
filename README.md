# Meridian Pay

A fictional B2B payments and financial operations platform, built as a realistic engineering workspace for experimenting with AI-assisted software development.

Merchants accept payments, manage balances, issue refunds, receive payouts, and reconcile settlements. Platform operators investigate risk alerts, resolve exceptions, and manage financial operations.

## Project goals

- Build a substantial, working repository with interconnected business domains.
- Develop the system incrementally through realistic releases and schema changes.
- Support local development with simulated payment providers and synthetic data.
- Create a workspace for cross-domain feature development, debugging, code review, and repository navigation.

## Current release — Phase 3 financial operations

Java financial-core owns merchant onboarding, API keys, member sessions, payment state, refunds, settlements, balances, payouts, command recovery, balanced journals and financial events in PostgreSQL. The Go provider-gateway simulates payment processing and external refunds and payouts. Phase 3 adds risk review, chargebacks, reconciliation, merchant statements and a separate Go reporting worker.

```sh
make up
make integration
```

For a native installation with Java, Go, Maven and PostgreSQL, use `make local`. The local services listen on ports 8080, 8081 and 8082. See the [Phase 1 runbook](docs/runbooks/phase1.md) for native setup and the [Phase 2 runbook](docs/runbooks/phase2.md) for onboarding, refunds, settlement, payouts and recovery. See the [Phase 3 runbook](docs/runbooks/phase3.md) for operational workflows. Use `make test` for language-specific tests and `make loc` to measure maintained code.

## Documentation

- [Product roadmap](docs/roadmap.md)
- [Architecture](docs/architecture.md)
- [Business glossary](GLOSSARY.md)
- [Financial-core API](contracts/openapi/financial-core.yaml)
- [Merchant management API](contracts/openapi/merchant-management.yaml)
- [Merchant identity API](contracts/openapi/merchant-identity.yaml)
- [Money movement API](contracts/openapi/money-movement.yaml)
- [Provider-gateway API](contracts/openapi/provider-gateway.yaml)
- [Risk API](contracts/openapi/risk.yaml)
- [Dispute API](contracts/openapi/disputes.yaml)
- [Reconciliation API](contracts/openapi/reconciliation.yaml)
- [Reporting API](contracts/openapi/reporting.yaml)
- [Financial transaction decision](docs/adr/0001-transactional-financial-core.md)
- [Merchant funding decision](docs/adr/0002-merchant-funding-and-reservations.md)
- [Dispute and reconciliation decision](docs/adr/0003-dispute-debt-and-reconciliation.md)

The long-term target is 300,000–500,000 lines of maintained code using Java and Go. Phase releases are measured against their functional acceptance criteria and approximate cumulative size ranges.
