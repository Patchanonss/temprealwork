# Phase 6 engineering simulation

Meridian Pay provides a runnable engineering testbed with realistic cross-domain work. Existing phase releases and architectural decisions form the project history. Exercises are designed to be completed independently so an agent can receive a specific task with ordinary repository context.

## Select an exercise

| Activity | Resources |
| --- | --- |
| Implement features or investigate suspected defects | [20 engineering tickets](backlog.md) |
| Triage operational incidents and rehearse recovery | [Eight runnable incidents](../incidents/README.md) (`INC-001`–`INC-008`) |
| Review a proposed change | [Three review patches](reviews/README.md) |
| Determine module ownership | [Domain teams](ownership.md) |
| Review historical design choices | [Release timeline](#release-timeline), [ADRs](../adr/) |

Start a dedicated branch or worktree for a selected task. Include its ID in the issue description or agent prompt. For incident exercises, create the evidence first and give the resulting bundle to the investigator. Review exercises can be assessed from their diff or applied in an isolated checkout. The Phase 5 commit remains the immutable baseline for patch applicability checks. The current main branch provides the stable runtime for incident investigations.

GitHub issue templates cover feature requests, bugs, and incident investigations. The PR template records compatibility, financial impact, and verification. Local backlog IDs can be referenced when opening real issues or pull requests.

## Release timeline

| Commit | Release | Main design change |
| --- | --- | --- |
| `7f4e99d` | Phase 1 | Payment state machine, transactional accounting, provider simulation and recovery |
| `33aac7a` | Phase 2 | Merchant lifecycle, identity, refunds, balance availability and payouts |
| `e557839` | Phase 3 | Risk, disputes, reconciliation and reporting |
| `681e294` | Phase 4 | Portals, gateway, pinned provider routing and durable webhooks |
| `8271cf6` | Phase 5 | Operational readiness, contract checks, synthetic load and restart verification |
| `44d0902` | Phases 7–8 | Microservice extraction (`merchant-management`, `risk-engine`, `settlement-operations`), Kafka/Redis, fees, reserves, and payout governance |
| Current | Phases 9–11 | Payment core v2 & multi-provider failover, Go hardening, modular portals & full test pyramid, Prometheus `/metrics`, W3C `traceparent`, `OPS-701`/`OPS-702`, and modular CI |

Use `git show <commit>` to view a particular release and its migrations. The [roadmap](../roadmap.md) records each phase's implemented scope and remaining product growth.

## Assess an agent run

Evaluate whether the result reproduces the scenario, identifies the correct domains and contracts, and explains observed behavior with evidence. Implementations should preserve merchant isolation, monetary arithmetic, journal integrity and durable command identities. Run targeted tests and the wider relevant verification suite. A review should report concrete findings, severity and references, or explain why the inspected behavior satisfies the existing contract.

Compare agent runs using the same issue or incident. Record the baseline commit, input evidence, tests executed, elapsed time, observed defects, and whether the solution satisfies the ticket's acceptance criteria. The [Phase 5 runbook](../runbooks/phase5.md) provides the environment and verification commands.
