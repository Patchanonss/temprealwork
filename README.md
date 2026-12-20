# Meridian Pay

A fictional B2B payments and financial operations platform, built as a realistic engineering workspace for experimenting with AI-assisted software development.

Merchants accept payments, manage balances, issue refunds, receive payouts, and reconcile settlements. Platform operators investigate risk alerts, resolve exceptions, and manage financial operations.

## Project goals

- Build a substantial, working repository with interconnected business domains.
- Develop the system incrementally through realistic releases and schema changes.
- Support local development with simulated payment providers and synthetic data.
- Create a workspace for cross-domain feature development, debugging, code review, and repository navigation.

## Current release — Phase 1 payment foundation

Java financial-core owns payment state, command recovery, balanced journals and financial events in PostgreSQL. The Go provider-gateway simulates processor approvals, declines, lost responses and duplicate callbacks.

```sh
make up
make integration
```

For a native installation with Java, Go, Maven and PostgreSQL, use `make local`. The local services listen on ports 8080 and 8081. See the [runbook](docs/runbooks/phase1.md) for native setup, a working payment example and recovery queries. Use `make test` for language-specific tests and `make loc` to measure maintained code.

## Documentation

- [Product roadmap](docs/roadmap.md)
- [Architecture](docs/architecture.md)
- [Business glossary](GLOSSARY.md)
- [Financial-core API](contracts/openapi/financial-core.yaml)
- [Provider-gateway API](contracts/openapi/provider-gateway.yaml)
- [Financial transaction decision](docs/adr/0001-transactional-financial-core.md)

The long-term target is 300,000–500,000 lines of maintained code using Java and Go. Phase releases are measured against their functional acceptance criteria and approximate cumulative size ranges.
