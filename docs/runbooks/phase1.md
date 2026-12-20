# Payment foundation runbook

## Run with containers

Install Docker with Compose and start its daemon. From the repository root:

```sh
make up
curl http://127.0.0.1:8080/health
curl http://127.0.0.1:8081/health
make integration
```

Compose creates persistent named volumes for PostgreSQL and the simulated processor. Use `make down` to stop the services while retaining data and `make logs` for troubleshooting.

## Run with native tools

Prerequisites are Java 17, Maven, Go 1.22 or later, PostgreSQL 14 or later, Python 3 and Make.

Run the complete stack in the foreground with:

```sh
make local
```

The native launcher initializes a repository-local PostgreSQL cluster on port 15432, builds and starts both applications, and stops its processes on Ctrl+C. Data remains under `.local/`. Set `MERIDIAN_LOCAL_STATE=.local/another-stack` for an isolated local data directory. Use another terminal for `make integration`. Set `MAVEN=/path/to/mvn` if Maven is installed outside your shell path.

For manual management, start a dedicated local PostgreSQL instance and create database `meridian` with user `meridian`. Override environment variables for your local configuration.

Build both applications:

```sh
make build
```

If Maven is installed outside the shell path, set `MAVEN=/path/to/mvn` when invoking Make.

In one terminal:

```sh
PROVIDER_STATE_FILE=.local/provider-state.json .local/provider-gateway
```

In another:

```sh
DATABASE_URL=jdbc:postgresql://127.0.0.1:5432/meridian \
DATABASE_USER=meridian DATABASE_PASSWORD=meridian \
java -jar services/financial-core/target/financial-core-0.1.0.jar
```

Run `make test` for domain and processor tests and `make integration` for the full payment scenarios. Run `make database-test` with the native stack or `make compose-database-test` with Compose to check the database constraints directly. The integration suite creates unique synthetic merchants and leaves their records in the development database.

## Make a payment

Create a 10.00 USD payment intent, authorize it, then capture 6.00 USD.

```sh
base=http://127.0.0.1:8080/v1/merchants/demo_merchant/payments
payment=$(curl -fsS -X POST "$base" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-create-001' \
  -d '{"amountMinor":1000,"currency":"USD","scenario":"APPROVE"}')
id=$(printf '%s' "$payment" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
curl -fsS -X POST "$base/$id/authorize" -H 'Idempotency-Key: demo-authorize-001'
curl -fsS -X POST "$base/$id/capture" -H 'Idempotency-Key: demo-capture-001' \
  -H 'Content-Type: application/json' -d '{"amountMinor":600}'
curl -fsS "$base/$id/journal"
```

The captured payment has an authorized amount of 1000 minor units and a final captured amount of 600 minor units. Its journal debits PROCESSOR_RECEIVABLE and credits MERCHANT_PAYABLE:demo_merchant for 600 minor units each.

## Diagnose an unknown outcome

A 503 during a financial command means its outcome may already exist at the processor. Retry the same endpoint using the same idempotency key and request, or allow automatic recovery to retry it. The service periodically claims due commands using a database lock and backs off repeated failures.

For a local investigation, connect to the development database and inspect:

```sql
SELECT id, payment_id, operation, state, attempt_count, next_attempt_at
FROM payment_command
WHERE state = 'PENDING'
ORDER BY next_attempt_at;

SELECT id, payment_id, command_id, event_type, created_at, published_at
FROM financial_event
ORDER BY created_at DESC LIMIT 20;
```

The processor state file stores the original operation requests and outcomes using their command IDs. Keep the financial database and processor state volume together when restarting the test environment. The event table is a durable outbox for a later event publisher.

## Simulated development configuration

| Setting | Default |
| --- | --- |
| Core bind and port | 127.0.0.1:8080 |
| Provider bind | 127.0.0.1:8081 |
| Provider timeout | 1500 ms |
| Recovery poll | 5000 ms |
| Initial recovery eligibility | 30 seconds |
| Recovery delay | 30 seconds with capped exponential backoff |
| Provider state file | .local/provider-state.json |
| Provider callback URL | http://127.0.0.1:8080/internal/v1/provider-callbacks |

The Phase 1 payment example uses the local launcher's compatibility option for unregistered merchant IDs. Registered merchants use the Phase 2 authentication workflow described in [the Phase 2 runbook](phase2.md). The provider inter-service secret is configurable for local simulation.
