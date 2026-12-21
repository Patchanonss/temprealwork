# 0004. Use a public gateway and durable webhook delivery leases

Status accepted for the Phase 4 increment.

## Context

The merchant and operations portals must use the same financial APIs as programmatic clients. Internal provider callbacks and worker commands must stay outside the public gateway. Financial updates already persist outbox records in the same transaction as accounting changes.

Webhook delivery can fail after the financial transaction commits, including when a receiver processes a request but loses its response. A worker can stop while a delivery is claimed.

## Decision

The Go merchant-gateway serves both React portals and routes public merchant, session and operations paths to financial-core. CSV exports route to reporting-worker. The gateway attaches a request identifier, bounds request bodies and forwards only the relevant public credentials. Financial-core remains the authority for merchant and operations access.

The existing PostgreSQL outbox is materialized into merchant-scoped notification events and subscription deliveries in one transaction. Payment, movement, dispute and risk event sources are supported. The Go notification-service claims due deliveries using an authenticated internal API, sends signed requests to configured origins, and reports delivery outcomes. Leases expire and are recoverable by another worker. Attempts, retry delays and dead-letter status persist independently of the worker process.

A subscription's signing secret is returned on creation and kept inside financial-core for worker signing. The receiver identifies a logical event by event ID. Delivery is at least once, with duplicate effects prevented by the receiver's event handling.

Provider routes are configured by merchant and currency. Financial-core assigns a provider to each payment when it is created. Authorization, capture, cancellation and refund retain this assignment through retries and route changes. Existing payments are backfilled to the original card simulator.

## Consequences

The initial asynchronous system runs with the existing database and native development toolchain. A Kafka deployment can later consume the durable event history, while preserving merchant routing, event identity, signing and delivery guarantees. Worker and gateway processes are independently deployable, and the portals share a single authenticated API origin.
