# Architecture

Meridian Pay uses a polyglot monorepo. Java owns long-lived financial workflows and business invariants. Go handles provider communication, edge traffic and independent processing workloads. Shared contracts allow both languages to evolve across releases.

## Technology choices

| Area | Planned technology |
| --- | --- |
| Financial services | Java 17 initially, Spring Boot, Maven |
| Platform services | Go, standard HTTP libraries and focused dependencies |
| Persistence | PostgreSQL per owning service |
| Asynchronous events | Kafka, introduced after durable outbox processing exists |
| Internal contracts | HTTP and versioned OpenAPI/event schemas |
| Web portals | React and TypeScript |
| Local development | Docker Compose and local language toolchains |
| Test strategy | Domain tests, persistence tests, contract tests, end-to-end scenarios |
| CI | GitHub Actions |

The Java baseline matches the available local JDK. Framework and infrastructure versions will be pinned as their corresponding services are introduced.

## Initial ownership

| Service | Language | Data and responsibility |
| --- | --- | --- |
| financial-core | Java | Payment lifecycle, journal entries, balances and durable financial commands |
| merchant-management | Java | Merchants, organizations, onboarding and access policies |
| settlement-operations | Java | Settlement batches, payouts, reconciliation and disputes |
| risk-engine | Java | Policy evaluation, alerts and manual review |
| merchant-gateway | Go | Merchant API traffic, request validation, authentication and routing |
| provider-gateway | Go | Processor adapters, provider requests and inbound callbacks |
| reporting-worker | Go | Export generation, ingestion jobs and read-model projections |
| notification-service | Go | Webhook delivery, subscriptions, retries and delivery tracking |

Start with financial-core and provider-gateway as the first integration. Add service boundaries when a domain needs independent ownership or scaling. Payment commands and their financial postings start in a single transactional boundary inside financial-core, allowing the first release to establish consistent financial behavior.

## Repository layout

```text
meridian-pay/
  services/
    financial-core/
    merchant-management/
    settlement-operations/
    risk-engine/
    merchant-gateway/
    provider-gateway/
    reporting-worker/
    notification-service/
  apps/
    merchant-portal/
    operations-portal/
  contracts/
    openapi/
    events/
  infrastructure/
    compose/
    migrations/
  tests/
    contract/
    end-to-end/
    performance/
  scripts/
  docs/
    adr/
    runbooks/
  .github/
    workflows/
```

Directories are added when they acquire maintained code or configuration.

## System interactions

```mermaid
flowchart LR
    Merchant --> Gateway[Merchant gateway / Go]
    Portal[Merchant portal] --> Gateway
    Gateway --> Core[Financial core / Java]
    Gateway --> Merchants[Merchant management / Java]
    Core --> Providers[Provider gateway / Go]
    Providers --> Simulators[Processor simulators]
    Simulators --> Providers
    Providers --> Core
    Core --> Ledger[(Financial database)]
    Core --> Events[Durable events]
    Events --> Settlement[Settlement operations / Java]
    Events --> Risk[Risk engine / Java]
    Events --> Reports[Reporting worker / Go]
    Events --> Notification[Notification service / Go]
    Ops[Operations portal] --> Settlement
    Ops --> Risk
    Ops --> Reports
```

## Engineering conventions

- Represent monetary amounts using exact decimal or integer minor-unit arithmetic with explicit currencies.
- Balance journal entries per currency and preserve posted entries through compensating reversals.
- Give each financial command a stable identity and enforce idempotency at its owning service.
- Preserve causation and correlation identifiers across service calls and events.
- Define status transitions and retry behavior explicitly for payment, refund and payout workflows.
- Maintain each service's schema through versioned migrations and access its data through its contracts.
- Exercise normal, concurrent, duplicate, out-of-order and partially failed operations in automated tests.
- Keep local workflows deterministic by using simulated providers and synthetic fixtures.

## Phase 1 implementation milestones

1. Establish reproducible Go and Java builds, local development commands and cross-language contracts.
2. Implement exact money values, payment lifecycle rules and balanced journal entries in financial-core.
3. Implement persistence, transactional capture, command idempotency and durable event records.
4. Build provider-gateway with a simulated processor and configurable success, decline, timeout and duplicate callback scenarios.
5. Connect Java payment orchestration to the Go provider gateway, test failure recovery and expose documented merchant endpoints.
6. Add executable integration scenarios for authorization, partial capture, cancellation, repeated requests and provider callbacks.

## Phase 2 implementation

Merchant lifecycle and money movement are separate Java packages within financial-core. The merchant and settlement service boundaries remain future extraction points. Keeping the initial payable, available and reserved amounts in one transactional database prevents a refund, settlement and payout from consuming the same funds. See [ADR 0002](adr/0002-merchant-funding-and-reservations.md).

The Go provider now supports idempotent external refunds and payouts. Its simulated processor reconstructs capture amounts from legacy snapshots. Financial-core maintains two durable command histories, payment commands and money movements, which share the journal and merchant-scoped idempotency lock.

## Phase 3 implementation

Risk, dispute and reconciliation modules reside in financial-core and share existing transaction invariants. Dispute records and reversal journals extend the immutable ledger. The provider gateway exports persisted merchant-attributed outcomes through an internal statement contract, and financial-core imports, matches and records reconciliation exceptions. The financial activity view supplies merchant statements and operations queue summaries.

The Go reporting-worker is independently deployable and generates authenticated CSV reports through the financial-core statement API. It applies the same merchant access rules and does not store caller credentials. See [ADR 0003](adr/0003-dispute-debt-and-reconciliation.md).

## Phase 4 implementation

Merchant and operations portals are separate React/TypeScript applications sharing API, component and style modules. The Go merchant-gateway serves both builds and proxies public routes to financial-core or reporting-worker, with internal routes excluded.

The Go notification-service claims durable leases from the core, signs webhook event envelopes, delivers requests to configured origins and reports outcomes. Financial-core materializes the existing financial, movement, dispute and risk outboxes into durable event and delivery records. The initial worker protocol uses the transactional outbox and HTTP claims, with Kafka remaining an expansion point.

Merchant/currency routes select either the card or bank simulator and are pinned to each payment at creation. See [ADR 0004](adr/0004-gateway-and-durable-webhook-delivery.md).

## Phase 5 implementation

The financial-core readiness endpoint checks database connectivity. Gateway readiness checks the core and reporting worker, while liveness endpoints remain independent of downstream health. Gateway and core correlate HTTP request logs using a constrained request identifier. An operations-authenticated, read-only database snapshot exposes applied migration checksums and pending or overdue durable work. CI verifies contract structure, migration registration, language builds, end-to-end scenarios, SQL integrity, synthetic load and persisted state after restart. See the [operational maturity runbook](runbooks/phase5.md).

## Phase 6 implementation

The [engineering simulation guide](engineering/README.md) maps existing technical and financial domains to practice teams and tasks. Reproducible incident scenarios interact with the public gateway and capture correlation identifiers and business observations for investigation. Review patches and historical releases support isolated code review experiments. The running platform is the stable comparison baseline.
