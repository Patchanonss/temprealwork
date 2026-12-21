# Engineering domain ownership

Meridian Pay models an organization with specialist teams. The teams below are simulation roles. GitHub's CODEOWNERS file routes reviews to the repository's actual owner. Team names in tickets identify the expertise and service boundaries to involve in an exercise.

| Team | Primary ownership | Review dependencies |
| --- | --- | --- |
| Payments | `financial-core/application`, `domain`, `persistence`, payment API | Money Movement, Integrations, Risk |
| Money Movement | `financial-core/movement`, settlement, payouts, refunds, financial journals | Payments, Disputes, Financial Operations |
| Identity | `financial-core/identity`, merchant access interceptors and tokens | Merchant Experience, Platform |
| Merchant Experience | `financial-core/merchant`, `apps/merchant-portal`, `apps/operations-portal`, shared portal components | Identity, API-owning team |
| Risk | `financial-core/risk` | Payments, Operations |
| Disputes | `financial-core/dispute` | Money Movement, Financial Operations |
| Financial Operations | `financial-core/reconciliation`, imported statements and exception workflow | Payments, Money Movement, Reporting |
| Reporting | `financial-core/reporting`, `services/reporting-worker` | Financial Operations, Identity |
| Integrations | `financial-core/provider`, `routing`, `services/provider-gateway` | Payments, Money Movement |
| Notifications | `financial-core/notification`, `services/notification-service`, webhook event schema | Payments, Money Movement, Platform |
| Platform | `services/merchant-gateway`, `financial-core/operations`, build scripts, CI, Compose | All service owners |
| Operations | Operational workflows, runbooks and operations portal | Financial Operations, Platform, Identity |

Java package paths above are relative to `services/financial-core/src/main/java/io/meridian/`. Interface changes require review from API producers and consuming teams. For example, a payout response change affects Money Movement, the merchant gateway contract and any portal workflow that displays the state. Shared financial database changes require the owners of affected invariants to review the migration together.
