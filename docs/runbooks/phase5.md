# Operational maturity

## Verification

Use the native launcher or Compose as described in the earlier runbooks. Python 3 and Ruby (with its standard YAML library) are required for the offline contract check. The CI workflow runs language tests, Go race detection, production portal builds, all integration suites, SQL constraints, synthetic financial load and a core restart check.

```sh
make test
make integration
make database-test
make load-test
```

The contract checker validates OpenAPI and event schema structure and resolves local references. It checks that all numbered SQL migrations are registered in order. Financial-core verifies the applied migration prefix and checksums at startup, rejecting missing history entries, unexpected versions or changes to applied files. Always add a new migration for schema changes and preserve the existing files.

## Readiness, metrics, and distributed tracing

`GET /health` remains a process-level liveness check. `GET /ready` checks PostgreSQL connectivity on all four Java services, provider storage on `provider-gateway`, and upstream readiness on `merchant-gateway` with a three-second deadline. A failure returns HTTP 503.

All eight services expose `GET /metrics` in Prometheus text exposition format (`text/plain; version=0.0.4; charset=utf-8`), reporting `meridian_service_info`, `meridian_http_requests_total`, `meridian_http_request_duration_seconds` histograms, `meridian_http_requests_in_flight`, and JVM/Go runtime gauges (`financial-core` additionally exports `meridian_queue_depth` and `meridian_queue_oldest_pending_age_seconds`).

Every service accepts or creates both `X-Request-Id` and W3C `traceparent` (`00-<trace-id>-<span-id>-<flags>`), preserving the upstream `trace-id` while rotating `span-id`, forwarding `traceparent` across outbound HTTP and Kafka outbox headers, and logging `request_id`, `trace_id`, and `span_id` without exposing credentials, bodies, or query strings.

## Inspect outstanding work

```sh
curl -fsS http://127.0.0.1:8083/ops/v1/operational-health \
  -H "X-Ops-Secret: ${OPS_SECRET:-local-ops-secret}"
```

The operations-only response contains migration versions and SHA-256 checksums, counts of outstanding payment commands, pending money movements, open webhook deliveries, due commands, dead deliveries, expired webhook leases, and Kafka outbox counts, plus `oldestPendingAgeSeconds` (`OPS-701`) reporting the aggregate age in seconds of the oldest pending item per durable queue (`null` when empty, with zero merchant PII). Counts and ages come from a single read-only `REPEATABLE READ` PostgreSQL snapshot. A growing due-command count or rising oldest-pending age indicates that external outcomes or recovery require investigation. Dead webhook deliveries require review and may be replayed through the Phase 4 workflow. An expired lease is recoverable by the notification worker.

## Synthetic load

Run against an isolated local development stack. Every invocation creates new synthetic merchants with unique IDs and exercises parallel payment creation, authorization and capture, including idempotent replays. The workload seed controls the generated amounts. The output reports full payment workflow p95 latency, throughput and total captured minor units. Each merchant's pending balance is verified against the expected captured total.

```sh
python3 scripts/synthetic_load.py --merchants 8 --payments 200 --workers 8 --seed 5
```

An optional `--max-p95-ms` applies a caller-selected latency budget to the whole workflow. Results depend on hardware, parallelism, database size and simulator settings. Synthetic records persist in the selected development database.

## Restart verification

For Compose, verify that a real merchant record and migration history survive a core restart.

```sh
python3 scripts/verify_restart.py -- docker compose -f infrastructure/compose/compose.yaml restart financial-core
```

The script waits for readiness, creates a synthetic merchant, records the migration checksums, initiates a payment authorization with a simulated unknown provider outcome, invokes the supplied restart command, and verifies the persisted values and automatic command recovery. It then replays the same command identity. Existing payment and movement integration scenarios cover additional unknown provider outcomes.

For disaster recovery of the native simulator, stop the isolated stack before taking a coordinated backup of its PostgreSQL data and provider state. Use the automated restore rehearsal CLI (`OPS-702`) with caller-selected disposable directories and unused ports:

```sh
python3 scripts/restore_rehearsal.py \
  --source-state .local/source \
  --backup-dir .local/backup-rehearsal \
  --restore-state .local/restore-rehearsal \
  --merchant-id <known-merchant-id>
```

The rehearsal CLI verifies that the source PostgreSQL cluster is stopped (rejecting an active `postmaster.pid`), copies PostgreSQL data and `provider-state.json` together with a SHA-256 manifest, preserves the source directory untouched, boots the restored stack on isolated ports, and verifies migration history, the known merchant, provider readiness, and all SQL ledger/settlement constraints before shutting the rehearsal stack down cleanly. Use `--dry-run` to validate coordinated copy and checksum integrity without launching services.

## Security checks

The Phase 5 integration suite verifies the operations secret, gateway internal-route isolation, merchant tenant isolation, read-only roles and request ID propagation. Native and Compose development defaults use simulated credentials and may enable the Phase 1 legacy merchant-access compatibility mode. Use `LEGACY_MERCHANT_ACCESS=false` to require explicit credentials even for unregistered merchant IDs. The public gateway always requires credentials for merchant routes.
