# ADR 0005: Service Extraction (`merchant-management`, `risk-engine`) and Kafka Event Backbone

- **Status:** Accepted
- **Date:** 2026-12-22

## Context

Through Phase 6, Meridian Pay ran merchant lifecycle, member identity, risk evaluation, payment processing, money movement, disputes, reconciliation, and webhook materialization inside a single Java application (`financial-core`) sharing one PostgreSQL database (`meridian`), with outbound notifications driven solely by HTTP lease polling.

To mirror real mid–big scale organizational boundaries while preserving exact financial invariants and immutable migrations (`V001`–`V014`), the merchant/identity and risk domains needed independent deployables, isolated databases, explicit internal contracts, and an asynchronous event backbone.

## Decision

1. **Apache Kafka (KRaft) + Transactional Outbox Relay:**
   - Introduce a single-node Apache Kafka broker in KRaft mode in `infrastructure/compose/compose.yaml`.
   - Define versioned draft-2020-12 JSON event envelopes in `contracts/events/`:
     - `payment-event-v1.schema.json` → `meridian.payment.events.v1`
     - `merchant-event-v1.schema.json` → `meridian.merchant.events.v1`
     - `risk-event-v1.schema.json` → `meridian.risk.events.v1`
     - `settlement-event-v1.schema.json` → `meridian.settlement.events.v1`
   - Each Java service persists domain events inside the owning business transaction (outbox table) and relays them asynchronously via `OutboxPublisher` with idempotent producer settings, `merchantId` partition keys, exponential backoff retry topics (`*.retry`), and dead-letter topics (`*.dlt`).
   - Consumers track processed `eventId` values in `kafka_consumed_event` for idempotent at-least-once ingestion.
   - `KAFKA_ENABLED=false` remains supported for isolated unit tests and lightweight native runs without a local Kafka broker.

2. **Extract `services/merchant-management` (port `8085`, DB `meridian_merchants`):**
   - Owns merchant profiles, review history, API keys (with scoped permissions and rotation grace windows), merchant members, challenges, sessions (including active session listing and revocation), operator accounts with granular RBAC (`OPS_ADMIN`, `OPS_RISK`, `OPS_FINANCE`, `OPS_SUPPORT`, `OPS_READ_ONLY`), 4-eyes approval requests, and country-specific KYC/KYB rules & verification documents.
   - Retains `X-Ops-Secret` strictly as a deprecated compatibility mode gated by `ALLOW_LEGACY_OPS_SECRET`.
   - Exposes internal endpoints for cross-service enforcement:
     - `POST /internal/v1/auth/introspect` (cached for a short TTL by `financial-core`)
     - `GET /internal/v1/merchants/{merchantId}`
     - `POST /internal/v1/ops/authorize`

3. **Extract `services/risk-engine` (port `8086`, DB `meridian_risk`):**
   - Owns risk policies (amount, review, velocity, rolling exposure), merchant risk tier multipliers, custom multi-dimension rules (including shadow/dry-run mode), assessments with full explainability payloads (`RISK-401`), case assignment/escalation, and review history.
   - `financial-core` evaluates authorizations synchronously via `POST /internal/v1/risk/evaluate` with an explicit timeout (`RISK_TIMEOUT_MS`, default `1500ms`) and **fail-closed** policy (`503 risk_engine_unavailable` if unreachable or timed out).
   - `risk-engine` consumes `meridian.payment.events.v1` into `risk_velocity_event` while committing assessments atomically in `risk_assessment` so immediate sequential velocity checks remain strongly consistent.

4. **Expand-and-Contract Foreign Keys in `financial-core`:**
   - Applied migrations `V001`–`V014` in `financial-core` remain strictly immutable.
   - Existing `financial-core` tables (`beneficiary`, `dispute_case`, `reconciliation_run`, `merchant_provider_route`, `webhook_subscription`) retain their foreign keys referencing `merchant_profile(merchant_id)`.
   - `merchant_profile` inside `meridian` acts solely as a **read-model projection**, populated by Kafka `meridian.merchant.events.v1` events and read-through upserts from `MerchantClient` whenever `financial-core` verifies a merchant against `merchant-management`.
   - All merchant, identity, and risk HTTP write controllers are removed from `financial-core`; `merchant-gateway` routes them exclusively to `merchant-management` and `risk-engine`.

5. **Cross-Service Webhook Continuity:**
   - `financial-core` consumes `meridian.risk.events.v1` into `notification_event` and `webhook_delivery`, keeping `notification-service` webhook subscriptions for `risk.*` events working without changing merchant webhook contracts.

## Consequences

- **Positive:** True deployable service boundaries, independent databases and migration histories, realistic RBAC/4-eyes/KYC/risk depth, explicit failure modes (fail-closed risk evaluation), and durable async messaging with retry/DLT.
- **Trade-offs:** Local development and CI start 7 application processes and 3 PostgreSQL databases (+ Kafka in Compose). Short-lived introspection caching introduces a bounded 5-second revocation lag between `merchant-management` and `financial-core` unless invalidated via Kafka.
