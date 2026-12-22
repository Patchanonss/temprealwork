# Product and engineering roadmap

## Product

Meridian Pay is a multi-tenant payment platform for businesses. A merchant can integrate with the platform, collect customer payments, manage refunds, view balances, and receive payouts. Operations staff monitor funds movement, investigate disputes, and reconcile provider reports.

The repository models an established engineering organization with separate ownership of financial processing, merchant experience, and operational tooling. All external providers, customers, and monetary movements are simulated for development.

## Domains

| Domain | Responsibilities |
| --- | --- |
| Identity | Users, organizations, roles, permissions, sessions, API keys |
| Merchant onboarding | Business profiles, verification, approval workflows, account configuration |
| Payments | Payment intents, authorization, capture, cancellation, routing, provider callbacks |
| Ledger | Journal entries, accounts, posting rules, reversals, balance projections |
| Refunds | Full and partial refunds, provider status, allocation across captured funds |
| Settlement | Provider batches, fees, settlement schedules, funds availability |
| Payouts | Beneficiaries, payout requests, approval workflows, payout execution |
| Reconciliation | Statement imports, matching, exceptions, adjustment workflows |
| Risk | Transaction rules, velocity limits, review queues, case management |
| Disputes | Chargebacks, evidence, deadlines, representment, financial adjustments |
| Reporting | Merchant statements, transaction exports, operational dashboards |
| Notifications | Webhook subscriptions, delivery, retries, email and event preferences |
| Integrations | Simulated processors, bank interfaces, contract tests, provider configuration |
| Operations | Back-office tooling, audit events, incident investigation, access reviews |

## Releases

| Phase | Outcome | Exit criteria |
| --- | --- | --- |
| 0 | Product scope and architecture | Domain map, stack, repository layout, development conventions and initial milestones agreed |
| 1 | Payment processing foundation | A merchant can create, authorize and capture a payment using a simulated processor, with balanced ledger postings and automated tests |
| 2 | Merchant lifecycle and money movement | Onboarding, access control, refunds, balances, settlement and payouts work end to end |
| 3 | Financial operations | Reconciliation, disputes, reporting and risk review handle normal and exceptional workflows |
| 4 | Platform expansion | Merchant portal, operations portal, provider integrations, notifications and asynchronous processing are integrated |
| 5 | Operational maturity | CI, migrations, observability, synthetic load data, security checks, recovery workflows and versioned contracts are exercised |
| 6 | Engineering simulation | Repository history, documented architectural decisions, realistic issues and feature requests support multi-domain AI engineering experiments |
| 7 | Event backbone and identity/risk extraction | Apache Kafka (KRaft) event bus with durable outbox relay; independent `merchant-management` (operator RBAC, 4-eyes, country KYC) and `risk-engine` services with dedicated PostgreSQL databases |
| 8 | Settlement extraction and deep money movement | Independent `settlement-operations` service with dedicated DB, merchant fee schedules, rolling reserves/holds, scheduled settlements, payout governance, and operator-approved reconciliation adjustments |
| 9 | Payment core depth and Go service hardening | Multi-capture, authorization expiry, reversals, 3DS/SCA simulation, `/v2/` APIs, rule-based routing failover, 3rd provider simulator, paginated/async reporting exports, Kafka webhook/email delivery, and gateway rate limiting |
| 10 | Modular portals and full test pyramid | Feature-modular React portals with URL routing/deep-linking and full API coverage; Vitest/Playwright UI suites, live `tests/contract/`, and mixed-workload `tests/performance/` |
| 11 | Observability and GitHub simulation refresh | Prometheus `/metrics`, W3C `traceparent` correlation, queue-age health and restore rehearsal CLI, modular CI workflows, and refreshed distributed incidents/backlog for GitHub-driven AI workflows |

## Representative scenarios

1. A merchant retries a payment request after a network timeout. The platform returns the existing payment without creating a duplicate charge.
2. A payment is captured for a smaller amount than was authorized. Ledger postings and settlement calculations reflect the captured amount.
3. Concurrent partial refunds cannot exceed the remaining refundable amount.
4. A payout is requested before a settlement becomes available. The funds remain unavailable until the settlement's availability conditions are met.
5. A provider sends duplicate or out-of-order callbacks. Processing converges on a valid payment state.
6. A settlement report includes an unfamiliar transaction and an unexpected fee. Operations can investigate both exceptions and record their resolution.
7. A chargeback arrives after the merchant has received a payout. The platform records the financial consequence and creates an evidence submission deadline.

## Scale and quality

Target 300,000–500,000 lines of maintained code, including automated tests, schemas and infrastructure. Track production and test code separately. Exclude generated code, vendored dependencies, build artifacts, synthetic records and prose documentation from the target.

| Phase | Approximate cumulative LOC |
| --- | ---: |
| 1 | 20,000–40,000 |
| 2 | 70,000–110,000 |
| 3 | 130,000–200,000 |
| 4 | 220,000–320,000 |
| 5 | 300,000–450,000 |
| 6 | 300,000–500,000 |

These ranges guide planning. Each release must build and run locally, exercise its core business workflow, and retain compatibility with earlier data and interfaces where applicable. Increase the repository size through features, migrations, integrations, operational workflows, and realistic test coverage. If a milestone needs fewer lines, expand the product backlog with coherent business capabilities.

## Phase 1 implementation status

The executable payment foundation is the first repository increment. It includes the Java financial core, Go provider simulator, PostgreSQL migrations, payment lifecycle endpoints, transactional journals, idempotency, callback handling, recovery, contracts and automated tests.

The estimated Phase 1 size range remains a growth target. Additional payment-foundation capabilities for later increments include multiple provider adapters and routing rules, multiple capture policies, reversals, authorization expiry, merchant payment search and operational replay tools. Each addition should preserve the existing command identity, accounting and recovery guarantees.

## Phase 2 implementation status

The initial Phase 2 increment adds merchant profiles, review history, hashed API keys, organization membership, one-use login challenges, short-lived sessions and role-based access, refund allocation, pending and available balance calculations, settlement batches with fees, beneficiaries, payout approval and execution, reservations and recovery of external transfers. New movement journals coexist with original payment journals and preserve the Phase 1 migration history.

Additional scope for the Phase 2 size target includes granular access policies, verification documents, onboarding requirements by country, provider fee statements, payout schedules and more payment instrument and settlement policies.

## Phase 3 implementation status

The first Phase 3 increment implements risk policies and manual reviews, chargeback allocation and debt recovery, evidence deadlines and dispute resolution, provider-generated and manual statement imports, reconciliation exceptions and audit histories, merchant financial statements, an operations dashboard and a Go reporting worker for CSV exports.

The cumulative size targets remain open. Further financial operations scope includes additional risk policy dimensions, provider-specific statement formats, dispute lifecycle integrations, configurable correction approval workflows, asynchronous large exports and richer operational analytics.

## Phase 4 implementation status

The initial Phase 4 increment provides working merchant and operations portals, a Go public gateway, merchant-specific provider routing, distinct simulated card and bank adapters, financial event materialization, signed webhook delivery leases, retry and dead-letter handling and a simulated receiver. Existing financial operations are accessible through the gateway.

The cumulative size goals remain open. Further platform work includes Kafka-backed consumers, independently owned domain services, additional provider-specific protocols, asynchronous reporting exports, email delivery adapters, advanced portal workflows and configurable operational controls.

## Phase 5 implementation status

The operational maturity increment adds database and gateway readiness probes, request-ID correlation logs, authenticated migration and durable-work inspection, offline versioned contract checks, parallel synthetic payment load with balance verification, and restart verification. CI exercises these alongside earlier integration and database checks.

Further work includes centralized metrics and traces, sustained mixed-workload performance tests, dependency vulnerability scanning, independent service deployment and coordinated restore automation. The cumulative size goals remain open.

## Phase 6 implementation status

The engineering simulation increment adds domain ownership and repository guidance, issue and pull request templates, a twenty-ticket backlog, six executable incident scenarios that collect live API evidence, three isolated code-review patches, and a release timeline linked to existing commits and architecture decisions. CI exercises the scenario generator and checks patch applicability. The [engineering simulation guide](engineering/README.md) indexes the exercises.

The Phase 6 baseline stands at approximately 16,180 non-blank maintained LOC across 175 files (five services sharing one PostgreSQL database). Rather than attempting to jump directly to the 300,000–500,000 LOC long-term ceiling in one pass, the active expansion roadmap below targets a realistic mid–big company monorepo milestone first, after which the repository can continue growing organically through GitHub issues and pull requests.

## Active scale expansion plan (Phases 7–11)

**Active milestone target:** **85,000–120,000 maintained non-blank LOC** (~550–800 files), **8 independently deployable services** (4 Java + 4 Go), **4 isolated PostgreSQL databases** (one per owning Java service), **Apache Kafka (KRaft)** with durable transactional outbox publishing, modular multi-page React portals, and a complete test pyramid.

Every phase must expand code strictly through real service boundaries, domain invariants, contracts, UI workflows, and automated tests (no repetitive boilerplate padding), and must keep `make build`, `make test`, `make integration`, and Docker Compose green.

| Phase | Focus | Cumulative target LOC | Key milestone |
| --- | --- | ---: | --- |
| Baseline (Phase 6) | Current compact vertical slice | ~16,180 | 5 services, 1 DB, working end-to-end baseline |
| 7 | Kafka + `merchant-management` + `risk-engine` | 32,000–40,000 | First true distributed boundaries, Kafka outbox relay, Operator RBAC & country KYC |
| 8 | `settlement-operations` + fees/reserves/schedules | 52,000–65,000 | All 4 Java services extracted with own DBs, fee engine, rolling reserves & adjustments |
| 9 | Payment core depth + Go services hardening | 70,000–85,000 | Multi-capture, auth expiry, `/v2/` APIs, 3rd provider, async exports, gateway rate limiting |
| 10 | Modular portals + full test pyramid | 90,000–110,000 | URL routing, full API UI coverage, Vitest/Playwright, `tests/contract/`, `tests/performance/` |
| 11 | Observability + GitHub simulation refresh | 100,000–120,000 | `/metrics`, `traceparent`, modular CI, distributed incidents & refreshed GitHub backlog |

### Phase 7 — Kafka event bus and extraction of `merchant-management` and `risk-engine`

- Add Apache Kafka (KRaft) to Compose and local workflows, define versioned JSON event schemas under `contracts/events/`, and implement a transactional outbox publisher with retry/DLT handling.
- Extract `services/merchant-management` (Java + dedicated DB) with operator accounts, granular RBAC, 4-eyes approval policies, country-specific KYC/KYB requirements (`ONB-302`), active session listing (`ID-301`), and scoped API key rotation.
- Extract `services/risk-engine` (Java + dedicated DB) with multi-dimension risk rules, explainable assessments (`RISK-401`), case assignment/audit history, and Kafka-fed velocity tracking.
- Record the boundary design in ADR 0005 and add Java Spring/DB integration tests and `tests/end-to-end/phase7_test.py`.

### Phase 8 — Extraction of `settlement-operations` and deep money movement

- Extract `services/settlement-operations` (Java + dedicated DB) owning settlements, beneficiaries, payouts, disputes, and reconciliation, preserving balanced double-entry and reservation invariants across services (ADR 0006).
- Add a merchant pricing and fee engine, rolling reserves and manual holds, scheduled settlement batches, payout approval thresholds and audit history (`FUND-203`), refund allocation breakdown (`FUND-201`), concurrent payout/refund verification (`FUND-202`), dispute deadline queues (`DSP-402`), provider fee exception details (`REC-404`), and 4-eyes reconciliation adjustment journals.
- Add Java concurrency/persistence tests, SQL constraint tests, and `tests/end-to-end/phase8_test.py`.

### Phase 9 — Payment core depth, multi-provider routing, and Go service hardening

- Expand `financial-core` with multi-capture, authorization expiry (`PAY-103`), reversals/voids, simulated 3DS/SCA challenges, bounded time-range search and cursor pagination (`PAY-101`), rule-based routing with failover and route audit history (`INT-501`), and `/v2/` payment endpoints alongside `/v1/` compatibility adapters.
- Harden Go services: add a 3rd processor adapter, fault injection, `/ready`, and handler/adapter unit tests to `provider-gateway`; add paginated (`REP-405`) and asynchronous export jobs plus Kafka read-model projections to `reporting-worker`; add Kafka consumption, delivery filtering (`NTF-502`), endpoint circuit breakers, simulated email delivery, and worker unit tests to `notification-service`; add per-merchant rate limiting, SPA history fallback, and multi-service routing to `merchant-gateway`.
- Verify with `go test -race ./...` and `tests/end-to-end/phase9_test.py`.

### Phase 10 — Modular portals and full test pyramid

- Refactor `apps/merchant-portal` and `apps/operations-portal` into domain-modular feature directories with URL routing, deep-linking (`UI-601`), shared UI primitives, and coverage of all unexposed backend endpoints (operational health, journals, settlement items, KYC reviews, risk policies, async exports, session management).
- Add Vitest + React Testing Library unit/component tests and Playwright browser E2E tests.
- Add `tests/contract/` (live OpenAPI and Kafka event schema conformance) and `tests/performance/` (mixed-workload concurrent load and ledger-invariant checks), plus broader Java integration test coverage across all four Java services.

### Phase 11 — Observability, ops automation, and GitHub simulation refresh

- Add Prometheus `/metrics` and W3C `traceparent` propagation across all eight services, oldest-pending queue age in `/ops/v1/operational-health` (`OPS-701`), and an automated local backup/restore rehearsal CLI (`OPS-702`).
- Split CI workflows into modular per-service/per-layer pipelines with path filtering.
- Refresh `AGENTS.md`, `docs/engineering/ownership.md`, `CODEOWNERS`, runbooks, distributed incident scenarios in `scripts/engineering_scenarios.py`, and cross-service backlog/review exercises for ongoing GitHub-driven AI engineering workflows.
