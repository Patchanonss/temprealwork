# Meridian Pay engineering guidance

- [Architecture](docs/architecture.md) and [glossary](GLOSSARY.md): consult when changing service boundaries, financial state, or cross-service HTTP/Kafka interfaces across the 8 services (`financial-core`, `merchant-management`, `risk-engine`, `settlement-operations`, `merchant-gateway`, `provider-gateway`, `reporting-worker`, `notification-service`) or the 2 modular portals (`apps/merchant-portal`, `apps/operations-portal`).
- [Domain ownership](docs/engineering/ownership.md) and [.github/CODEOWNERS](.github/CODEOWNERS): consult for cross-domain changes, PR review routing, and shared schema/contract impacts.
- [Engineering simulation](docs/engineering/README.md) and [backlog](docs/engineering/backlog.md): consult when working on tickets, incident reproductions (`scripts/engineering_scenarios.py`), or review exercises.
- [ADRs](docs/adr/): consult before changing exact minor-unit arithmetic, balanced immutable journals, merchant-scoped authorization/idempotency, durable retry identities, or Kafka outbox semantics.
- Schema and contracts: add a newly numbered, registered migration per service (applied migration files are immutable); update `contracts/openapi/` or `contracts/events/` whenever HTTP or Kafka behavior changes.
- Observability: preserve `/metrics` (Prometheus text format), `/ready`, W3C `traceparent` propagation across HTTP and Kafka headers, and secret-free request logs.
- Verification: run targeted targets (`make java-test`, `make go-test`, `make portal-test`, `make contract-test`, `make simulation-test`) and full-stack checks (`make integration`, `make live-contract-test`, `make performance-test`, `make compose-database-test`, `make restore-rehearsal`). Use a disposable `MERIDIAN_LOCAL_STATE` for synthetic workloads and restore rehearsals ([runbooks](docs/runbooks/)).

## Sub-agent delegation

- Delegate broad repository searches, file discovery, and lengthy log or stack trace analysis to `explorer`.
- Delegate screenshot and browser output checks, UI and CSS layout reviews, and scoped repetitive boilerplate or test scaffolding to `terra_worker`.
- Select those named roles without model or effort overrides. Keep architecture decisions, multi-file logic edits, and integration in the main thread. Spawn directly from the main thread.
