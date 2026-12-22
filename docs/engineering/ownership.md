# Engineering domain ownership

Meridian Pay models an organization with specialist teams across its 8 backend services, 2 frontend portals, shared contracts, and CI/infrastructure layers. The teams below are simulation roles; [.github/CODEOWNERS](../../.github/CODEOWNERS) routes reviews to the repository's GitHub owner along the same directory boundaries.

| Team | Primary ownership | Review dependencies |
| --- | --- | --- |
| Payments | `services/financial-core` (`application`, `domain`, `persistence`, `api`, `routing`), `contracts/openapi/payments*.yaml` | Money Movement, Integrations, Risk |
| Money Movement | `services/settlement-operations`, `services/financial-core` (`movement`, `dispute`), `contracts/openapi/{settlements,payouts,refunds,fee-schedules}.yaml` | Payments, Disputes, Financial Operations |
| Identity | `services/merchant-management` (`identity`, `auth`, `operators`, `sessions`), `services/financial-core/merchant`, Redis auth cache | Merchant Experience, Platform |
| Merchant Experience | `apps/merchant-portal`, `apps/operations-portal`, `apps/shared`, `tests/e2e-ui`, `services/merchant-management` (`merchant`, `kyc`) | Identity, API-owning team |
| Risk | `services/risk-engine`, `contracts/openapi/risk*.yaml`, `contracts/events/risk-event.v1.schema.json` | Payments, Operations |
| Disputes | `services/settlement-operations` (dispute deadline queues), `services/financial-core/dispute`, `contracts/openapi/disputes.yaml` | Money Movement, Financial Operations |
| Financial Operations | `services/settlement-operations` (reconciliation, 4-eyes adjustments), `services/financial-core/reconciliation` | Payments, Money Movement, Reporting |
| Reporting | `services/reporting-worker`, `services/financial-core/reporting`, `contracts/openapi/reporting.yaml` | Financial Operations, Identity |
| Integrations | `services/provider-gateway`, `services/financial-core` (`provider`, `routing`), `contracts/openapi/provider-*.yaml` | Payments, Money Movement |
| Notifications | `services/notification-service`, `services/financial-core/notification`, `contracts/openapi/webhooks.yaml`, `contracts/events/` | Payments, Money Movement, Platform |
| Platform | `services/merchant-gateway`, `*/operations/*` (`/metrics`, `/ready`, `traceparent`, `OPS-701`), `scripts/`, `.github/workflows/`, `infrastructure/`, `tests/contract/`, `tests/performance/` | All service owners |
| Operations | `docs/runbooks/`, `docs/incidents/`, `docs/engineering/`, `apps/operations-portal/src/features/health` | Financial Operations, Platform, Identity |

Interface changes require review from both API/event producers and consuming teams. For example, a payout or settlement contract change affects Money Movement, `merchant-gateway`, `operations-portal`, and live contract tests (`tests/contract/openapi_conformance_test.py`). Database migrations require owners of affected invariants to review together and verify SQL constraints (`tests/database/`).
