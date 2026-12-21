# Platform expansion

## Start the platform

Install Java 17, Maven, Go, Node.js, npm, Python, PostgreSQL and Make. Run the native stack:

```sh
make local
```

Or use Docker Compose with `make up`. The build creates both React portals and all five services. The launcher initializes or upgrades the local database, starts the services, and stops its processes on Ctrl+C.

| Service | Local address |
| --- | --- |
| Financial core | http://127.0.0.1:8080 |
| Provider gateway | http://127.0.0.1:8081 |
| Reporting worker | http://127.0.0.1:8082 |
| Merchant gateway and portals | http://127.0.0.1:8083 |
| Notification service and simulated receiver | http://127.0.0.1:8084 |

Open the [merchant portal](http://127.0.0.1:8083/merchant/) or the [operations portal](http://127.0.0.1:8083/operations/).

## Use the portals

1. Sign in to the operations portal using the configured `OPS_SECRET` (the local default is `local-ops-secret`).
2. Create a merchant in the directory, select it, and submit and approve its onboarding application.
3. Open Access and issue an ADMIN API key, or invite a member and copy the challenge token.
4. Open the merchant portal and sign in with the merchant ID and key or exchange the login challenge.
5. Create, authorize and capture a payment. View balances, payment details and provider assignment.
6. Use the operations Funds page to settle captured payments. Request a payout in the merchant portal, then approve and execute it in operations.
7. Review disputes, risk assessments, statements and webhook deliveries using the corresponding pages.

Credentials remain in the browser session's in-memory state. Signing out clears the portal state. Member sessions can also be revoked through the financial API.

## Gateway

The gateway allows merchant API, member session and operations routes. It sends CSV requests to the reporting worker and all other public operations to financial-core. Internal provider callbacks and notification worker endpoints are excluded from its route table. The gateway requires a bearer credential on merchant routes even when the direct core's Phase 1 compatibility mode is enabled.

Each request receives an `X-Request-Id`. Requests larger than 4 MiB are rejected.

## Provider routing

Operations can configure a merchant/currency route on the Funds page or through the API:

```sh
curl -fsS -X PUT http://127.0.0.1:8083/ops/v1/merchants/demo_phase2/provider-routes/USD \
  -H 'X-Ops-Secret: local-ops-secret' -H 'Content-Type: application/json' \
  -d '{"provider":"BANK_SIMULATOR"}'
```

The card adapter is the default. The bank adapter supports USD, EUR, GBP, THB, SGD and JPY payment currencies in the simulation. Payouts use its simulated bank transfer interface. Changing a route affects newly created payments. Existing payments retain their original assigned provider and refunds use the capture's provider.

## Asynchronous webhooks

Create a subscription on the merchant Webhooks page using ADMIN access. For a native stack, use a target such as:

```text
http://127.0.0.1:8084/simulator/webhooks/demo_phase2/success
```

For Compose, enter `http://notification-service:8084/simulator/webhooks/demo_phase2/success` as the target. Substitute the actual merchant ID. The simulator's `flaky` mode rejects the first attempt and accepts the next, while `fail` always rejects delivery.

Set event types such as `payment.captured`, `refund.completed`, `payout.completed`, `dispute.opened` or `risk.review`. A single `*` subscribes to all supported financial event types. Matching begins with events occurring after subscription creation. Copy the signing secret returned once when the subscription is created.

The [event schema](../../contracts/events/webhook-event-v1.schema.json) defines the envelope. Webhook requests contain the following headers.

| Header | Value |
| --- | --- |
| X-Meridian-Event | Stable notification event UUID |
| X-Meridian-Timestamp | Unix timestamp in seconds |
| X-Meridian-Signature | Hex HMAC-SHA256 of timestamp, a dot, and raw request body |
| X-Meridian-Attempt | Delivery attempt sequence |

A receiver should verify the signature using its signing secret, enforce an appropriate timestamp window, and deduplicate event UUIDs. Retries preserve the event identity. The default simulation uses five attempts with exponential retry delay and a 30-second lease. Once exhausted, the delivery becomes DEAD and an admin can retry it. Disabling a subscription stops future events and outstanding queued retries. An already-started HTTP request may still complete.

The worker only sends requests to origins configured in `WEBHOOK_ALLOWED_ORIGINS`, a comma-separated list shared by the core and worker. The native default is the local simulator. In Compose the default is the notification-service container origin.

## Investigate delivery state

```sql
SELECT id, event_id, subscription_id, status, attempt_count, next_attempt_at, lease_expires_at
FROM webhook_delivery
ORDER BY created_at DESC LIMIT 30;

SELECT delivery_id, attempt_number, outcome, status_code, started_at, finished_at
FROM webhook_attempt
ORDER BY started_at DESC LIMIT 30;
```

The source event's published timestamp records durable materialization. It does not imply successful external delivery. A worker crash or lost acknowledgement leaves an expiring lease, and another worker can claim the delivery when its lease expires.

## Verification

Run `make test` for Java and Go tests and portal typechecking, `make integration` for Phases 1 through 4, and `make database-test` for rollback-only database integrity fixtures. `make compose-database-test` exercises the equivalent checks with containers.
