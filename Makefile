MAVEN ?= mvn
LOCAL_DB_PORT ?= 15432
COMPOSE = docker compose -f infrastructure/compose/compose.yaml

.PHONY: build test java-build go-build java-test go-test up down integration logs loc local database-test compose-database-test

build: java-build go-build

java-build:
	"$(MAVEN)" -B -f services/financial-core/pom.xml package

go-build:
	mkdir -p .local
	cd services/provider-gateway && go build -o ../../.local/provider-gateway ./cmd/gateway
	cd services/reporting-worker && go build -o ../../.local/reporting-worker ./cmd/reporting

test: java-test go-test

java-test:
	"$(MAVEN)" -B -f services/financial-core/pom.xml test

go-test:
	cd services/provider-gateway && go test ./...
	cd services/reporting-worker && go test ./...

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

database-test:
	psql -v ON_ERROR_STOP=1 -h 127.0.0.1 -p "$(LOCAL_DB_PORT)" -U meridian -d meridian -f tests/database/ledger_constraints.sql -f tests/database/movement_constraints.sql -f tests/database/dispute_constraints.sql

compose-database-test:
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/ledger_constraints.sql
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/movement_constraints.sql
	$(COMPOSE) exec -T database psql -v ON_ERROR_STOP=1 -U meridian -d meridian < tests/database/dispute_constraints.sql

loc:
	python3 scripts/count_loc.py
