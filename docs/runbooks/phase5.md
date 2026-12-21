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

## Readiness and request correlation

`GET /health` remains a process-level liveness check. `GET /ready` on financial-core checks PostgreSQL connectivity. Gateway readiness additionally checks core readiness and reporting-worker HTTP health with a three-second total upstream deadline. A failure returns HTTP 503. These endpoints expose no credentials or financial data.

The gateway assigns or accepts a constrained `X-Request-Id` and forwards it to financial-core. Both services log the request ID, final HTTP status and elapsed milliseconds. Core logs also include the matched route template. Search the logs with a request ID from a response to correlate gateway and core activity. Request credentials, bodies and query parameters are excluded from these request logs.

## Inspect outstanding work

```sh
curl -fsS http://127.0.0.1:8083/ops/v1/operational-health \
  -H "X-Ops-Secret: ${OPS_SECRET:-local-ops-secret}"
```

The operations-only response contains migration versions and SHA-256 checksums, and counts of outstanding payment commands, pending money movements, open webhook deliveries, due commands, dead deliveries and expired webhook leases. Counts come from a read-only consistent PostgreSQL snapshot. A growing due-command count indicates that external outcomes or recovery require investigation. Dead webhook deliveries require review and may be replayed through the Phase 4 workflow. An expired lease is recoverable by the notification worker.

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

For disaster recovery of the native simulator, stop the isolated stack before taking a coordinated backup of its PostgreSQL data and provider state. Copy the selected `.local/<state>/` directory into a separate backup location while all processes are stopped. To rehearse restoration, copy the backup into a new, empty repository-local state directory and start `make local` with `MERIDIAN_LOCAL_STATE` set to that directory and unused ports. Verify readiness, migration history, financial constraints and representative merchant records. Retain the original data directory. A coordinated snapshot keeps simulated provider command identities aligned with the financial database.

## Security checks

The Phase 5 integration suite verifies the operations secret, gateway internal-route isolation, merchant tenant isolation, read-only roles and request ID propagation. Native and Compose development defaults use simulated credentials and may enable the Phase 1 legacy merchant-access compatibility mode. Use `LEGACY_MERCHANT_ACCESS=false` to require explicit credentials even for unregistered merchant IDs. The public gateway always requires credentials for merchant routes.
