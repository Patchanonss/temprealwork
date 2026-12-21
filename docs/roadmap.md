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

The original maintained code scale target remains open. Further expansion should use the product backlog and domain boundaries to add substantial coherent features and tests.
