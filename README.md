# Meridian Pay

A fictional B2B payments and financial operations platform, built as a realistic engineering workspace for experimenting with AI-assisted software development.

Merchants accept payments, manage balances, issue refunds, receive payouts, and reconcile settlements. Platform operators investigate risk alerts, resolve exceptions, and manage financial operations.

## Project goals

- Build a substantial, working repository with interconnected business domains.
- Develop the system incrementally through realistic releases and schema changes.
- Support local development with simulated payment providers and synthetic data.
- Create a workspace for cross-domain feature development, debugging, code review, and repository navigation.

## Current release — Phase 6 engineering simulation

Java financial-core owns merchant onboarding, API keys, member sessions, payment state, refunds, settlements, balances, payouts, command recovery, balanced journals and financial events in PostgreSQL. The Go provider-gateway simulates payment processing and external refunds and payouts. Phase 3 adds risk review, chargebacks, reconciliation, merchant statements and a Go reporting worker. Phase 4 adds merchant and operations React portals, an API gateway, provider routing and durable asynchronous webhooks. Phase 5 introduces readiness checks, correlated request logs, an authenticated operational-health snapshot, contract checks, synthetic load and restart verification. Phase 6 adds a realistic engineering backlog, runnable incident exercises, ownership guidance and proposed code reviews.

```sh
make up
make integration
```

For a native installation with Java, Go, Maven and PostgreSQL, use `make local`. The local services listen on ports 8080 through 8084. Open the [merchant portal](http://127.0.0.1:8083/merchant/) or [operations portal](http://127.0.0.1:8083/operations/). See the [Phase 1 runbook](docs/runbooks/phase1.md) for native setup and the [Phase 2 runbook](docs/runbooks/phase2.md) for onboarding, refunds, settlement, payouts and recovery. See the [Phase 3 runbook](docs/runbooks/phase3.md) for financial operations and the [Phase 4 runbook](docs/runbooks/phase4.md) for the gateway, portals and webhook workflows. See the [Phase 5 runbook](docs/runbooks/phase5.md) for operational checks, load testing and recovery. Use `make test` for language-specific and contract checks and `make loc` to measure maintained code.

## Engineering simulation

Choose an [engineering exercise](docs/engineering/README.md), including feature tickets, incident investigations and proposed code reviews. Run `make simulation-test` to check the exercise catalog and patch applicability, or `make incident-test` on a disposable running stack to seed all incident scenarios. GitHub issue and PR templates support tracking the exercises.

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
- [Provider routing API](contracts/openapi/provider-routing.yaml)
- [Webhook API](contracts/openapi/webhooks.yaml)
- [Operational health API](contracts/openapi/operations-health.yaml)
- [Webhook event schema](contracts/events/webhook-event-v1.schema.json)
- [Financial transaction decision](docs/adr/0001-transactional-financial-core.md)
- [Merchant funding decision](docs/adr/0002-merchant-funding-and-reservations.md)
- [Dispute and reconciliation decision](docs/adr/0003-dispute-debt-and-reconciliation.md)
- [Gateway and webhook decision](docs/adr/0004-gateway-and-durable-webhook-delivery.md)

The long-term target is 300,000–500,000 lines of maintained code using Java and Go. Phase releases are measured against their functional acceptance criteria and approximate cumulative size ranges.
