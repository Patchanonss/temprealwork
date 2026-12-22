MAVEN ?= mvn
LOCAL_DB_PORT ?= 15432
COMPOSE = docker compose -f infrastructure/compose/compose.yaml

.PHONY: build test java-build go-build java-test go-test up down integration logs loc local database-test compose-database-test portal-build portal-test portal-e2e contract-test live-contract-test load-test performance-test simulation-test incident-test restore-rehearsal

build: java-build go-build portal-build

java-build:
	"$(MAVEN)" -B -f services/merchant-management/pom.xml package
	"$(MAVEN)" -B -f services/risk-engine/pom.xml package
	"$(MAVEN)" -B -f services/settlement-operations/pom.xml package
	"$(MAVEN)" -B -f services/financial-core/pom.xml package

go-build:
	mkdir -p .local
	cd services/provider-gateway && go build -o ../../.local/provider-gateway ./cmd/gateway
	cd services/reporting-worker && go build -o ../../.local/reporting-worker ./cmd/reporting
	cd services/merchant-gateway && go build -o ../../.local/merchant-gateway ./cmd/gateway
	cd services/notification-service && go build -o ../../.local/notification-service ./cmd/notification

portal-build:
	@test -d node_modules || npm ci --no-audit --no-fund
	npm run build

portal-test:
	@test -d node_modules || npm ci --no-audit --no-fund
	npm run typecheck
	npm test

portal-e2e:
	@test -d node_modules || npm ci --no-audit --no-fund
	npm run test:e2e

test: java-test go-test portal-test contract-test simulation-test

java-test:
	"$(MAVEN)" -B -f services/merchant-management/pom.xml test
	"$(MAVEN)" -B -f services/risk-engine/pom.xml test
	"$(MAVEN)" -B -f services/settlement-operations/pom.xml test
	"$(MAVEN)" -B -f services/financial-core/pom.xml test

go-test:
	cd services/provider-gateway && go test ./...
	cd services/reporting-worker && go test ./...
	cd services/merchant-gateway && go test ./...
	cd services/notification-service && go test ./...

up:
	$(COMPOSE) up --build -d

down:
	$(COMPOSE) down

logs:
	$(COMPOSE) logs -f

local:
	MAVEN="$(MAVEN)" python3 scripts/local_stack.py

integration:
	python3 tests/end-to-end/phase1_test.py -v
	python3 tests/end-to-end/phase2_test.py -v
	python3 tests/end-to-end/phase3_test.py -v
	python3 tests/end-to-end/phase4_test.py -v
	python3 tests/end-to-end/phase5_test.py -v
	python3 tests/end-to-end/phase7_test.py -v
	python3 tests/end-to-end/phase8_test.py -v
	python3 tests/end-to-end/phase9_test.py -v

database-test:
	psql -v ON_ERROR_STOP=1 -h 127.0.0.1 -p "$(LOCAL_DB_PORT)" -U meridian -d meridian -f tests/database/ledger_constraints.sql -f tests/database/movement_constraints.sql -f tests/database/dispute_constraints.sql -f tests/database/webhook_constraints.sql

compose-database-test:
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/ledger_constraints.sql
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/movement_constraints.sql
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/dispute_constraints.sql
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/webhook_constraints.sql
	$(COMPOSE) exec -T database-settlements psql -v ON_ERROR_STOP=1 -U meridian -d meridian_settlements < tests/database/settlement_constraints.sql

loc:
	python3 scripts/count_loc.py

contract-test:
	python3 scripts/check_contracts.py
	python3 tests/contract/event_schema_conformance_test.py -v
	python3 tests/contract/restore_rehearsal_test.py -v

restore-rehearsal:
	python3 scripts/restore_rehearsal.py --source-state "$(SOURCE_STATE)" --backup-dir "$(BACKUP_DIR)" --restore-state "$(RESTORE_STATE)" $(if $(MERCHANT_ID),--merchant-id "$(MERCHANT_ID)")

live-contract-test:
	python3 tests/contract/openapi_conformance_test.py -v

load-test:
	python3 scripts/synthetic_load.py

performance-test:
	python3 tests/performance/mixed_workload.py

simulation-test:
	python3 scripts/engineering_scenarios.py list
	python3 scripts/check_review_patches.py

incident-test:
	python3 scripts/engineering_scenarios.py seed all
