# ADR 0007: Payment Core Depth, Rule-Based Routing Failover, and Go Service Hardening

- **Status:** Accepted
- **Date:** 2026-12-22

## Context

Following the extraction of all four Java domain services (`financial-core`, `merchant-management`, `risk-engine`, `settlement-operations`) in Phases 7–8, the payment lifecycle still supported only single capture without authorization expiry, reversals, 3DS/SCA challenges, bounded time-range search, or failover routing, while the four Go services (`provider-gateway`, `reporting-worker`, `notification-service`, `merchant-gateway`) lacked production edge controls, Kafka/Redis integration, and resilience patterns.

## Decision

1. **Immutable Forward Migration (`V016__phase9_payment_depth_and_routing.sql`):**
   - Applied migrations `V001`–`V015` remain strictly immutable.
   - `V016` extends `payment` with `reversed_minor`, `auth_expires_at`, `capture_mode`, and `sca_required`, adds `payment_capture`, `payment_sca_challenge`, `provider_routing_rule`, and `provider_route_audit`, and replaces `validate_capture_accounting()` via `CREATE OR REPLACE FUNCTION` so PostgreSQL enforces exact ledger integrity across both multi-capture (`SUM` of approved captures) and compensating reversals while preserving Phase 1–8 error contracts.

2. **Payment v2 API (`/v2/merchants/{merchantId}/payments`) with `/v1/` Compatibility:**
   - Expose `/v2/` endpoints for multi-capture (`finalCapture`), simulated 3DS/SCA challenge completion (`/sca/complete`), reversals (`/reverse`), and cursor-paginated bounded time-range search (`from` inclusive, `to` exclusive).
   - Retain `/v1/` endpoints and response shapes untouched for backward compatibility across Phases 1–8.
   - Support explicit and scheduled authorization expiry (`PAY-103`) with `SELECT ... FOR UPDATE` race protection between capture and expiry.

3. **Rule-Based Provider Routing, Failover & Audit History (`INT-501`):**
   - Add a 3rd simulated processor adapter (`WALLET_SIMULATOR`) across `financial-core` and `provider-gateway`.
   - Evaluate priority-ordered merchant routing rules by currency and amount range, recording every route/rule mutation and automatic failover in `provider_route_audit`.
   - On retryable primary provider failure (`503`/timeout) during `AUTHORIZE`, fail over to the rule's `fallbackProvider` and pin the resolved provider to the payment.

4. **Go Services Hardening (`franz-go` + `go-redis/v9` behind Interfaces):**
   - **`provider-gateway`:** `WALLET_SIMULATOR`, multi-capture/reversal/expiry support, `POST/DELETE /internal/v1/faults` fault injection, and `GET /ready`.
   - **`reporting-worker`:** Multi-page statement export (`REP-405`, up to 50 pages / 50,000 rows), async export jobs (`/reports/exports`), and `franz-go` Kafka read-model projections (`/reports/activity-summary`).
   - **`notification-service`:** Per-origin webhook circuit breakers (`CLOSED` → `OPEN` → `HALF_OPEN`), simulated email delivery adapter (`/internal/v1/email/send`, `/simulator/emails`), and `franz-go` Kafka event consumption.
   - **`merchant-gateway`:** Per-merchant rate limiting via `go-redis/v9` (`REDIS_ENABLED=true`) with automatic in-memory fallback, SPA history fallback for `/merchant/*` and `/operations/*`, and routing for `/v2/` and async reporting endpoints.

## Consequences

- **Positive:** Production-grade payment lifecycle and edge/worker resilience using real Go Kafka (`franz-go`) and Redis (`go-redis/v9`) libraries while keeping unit tests fast and offline via interface injection.
- **Trade-offs:** Go services now carry pinned `go.sum` dependencies downloaded during Docker image builds.
