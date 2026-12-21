# Meridian Pay engineering guidance

- [Architecture](docs/architecture.md) and [glossary](GLOSSARY.md) describe domain boundaries and financial terminology. Consult them when a task changes financial state, ownership, or a cross-service interface.
- [Engineering simulation](docs/engineering/README.md) indexes feature tickets, incident reproduction and proposed code reviews. Open it when working on a Phase 6 exercise.
- [Domain ownership](docs/engineering/ownership.md) maps affected modules to review teams. Use it for cross-domain changes and reviews.
- Preserve exact minor-unit arithmetic, balanced immutable journals, merchant-scoped authorization and idempotency, and durable retry identities. Consult the relevant [ADRs](docs/adr/) before changing these invariants.
- Extend PostgreSQL schemas using a newly numbered, registered migration. Applied migration files are immutable. Update the maintained contract when changing HTTP or event behavior.
- Use `make test`, `make integration`, and `make database-test` for affected workflows. The [runbooks](docs/runbooks/) describe native and Compose setup. Use a disposable `MERIDIAN_LOCAL_STATE` for synthetic workloads.

## Sub-agent delegation

- Delegate broad repository searches, file discovery, and lengthy log or stack trace analysis to `explorer`.
- Delegate screenshot and browser output checks, UI and CSS layout reviews, and scoped repetitive boilerplate or test scaffolding to `terra_worker`.
- Select those named roles without model or effort overrides. Keep architecture decisions, multi-file logic edits, and integration in the main thread. Spawn directly from the main thread.
