# Numou Notification

Reusable, provider-neutral notification and inbox capability for Numou products and standalone services.

## Responsibility

Notification owns notification intent, recipient resolution through platform contracts, routing, templates, user preferences, a persistent inbox, and delivery orchestration. It integrates with Numou Event/Reliability, Identity, Tenant, and Security capabilities; it does not replace them.

The persistent inbox is the canonical user-visible record. Push, email, SMS, WhatsApp, and realtime transports are delivery channels.

## Modules

| Module | Responsibility |
|---|---|
| `notification-domain` | Domain model and invariants; framework-independent |
| `notification-application` | Use cases, orchestration, and ports |
| `notification-persistence-jdbc` | JDBC persistence and PostgreSQL integration |
| `notification-provider-http` | Optional HTTP-based provider implementations |
| `notification-adapter-quarkus` | Quarkus REST, CDI, security and validation boundary |
| `notification-adapter-quarkus-jdbc` | Quarkus/JDBC composition |
| `notification-adapter-numou-security` | Integration with host Numou security contracts |
| `notification-adapter-social-graph` | Optional social-graph recipient resolution |

Provider adapters must remain optional. Do not add vendor SDKs to domain or application modules.

## Platform baseline

- Target: Quarkus 4.x, Java 21 minimum.
- The shared Numou `numou-framework` parent owns the Quarkus BOM/plugin versions and compiler baseline. Upgrade that parent in coordination with the platform repository; do not independently version Quarkus extensions here.
- Quarkus 4 migration must explicitly audit Jackson 3, Hibernate ORM 8 / Jakarta Persistence 4, CDI 5, Jakarta REST 4, Vert.x 5, and OpenTelemetry/Micrometer defaults.

## Architecture and engineering guidance

- [Architecture](docs/ARCHITECTURE.md)
- [Quarkus 4 migration](docs/QUARKUS-4-MIGRATION.md)
- [Roadmap](docs/ROADMAP.md)
- [Engineering rules](AGENTS.md)

## Reliability principles

- Durable notification intent before external delivery.
- At-least-once processing with idempotency; no exactly-once delivery claims.
- Per-channel delivery state, attempts, bounded retries, dead-letter handling, and auditable replay.
- Tenant isolation enforced at repository and authorization boundaries.
- Provider credentials and device tokens protected by host-managed secrets/key services.

## Build

Build from the repository's supported Numou Maven workspace so the shared `numou-framework` parent is available. Use Java 21 or newer. The capability repository alone currently references that parent through a sibling-workspace relative path; a standalone build from this repository root is not self-contained.
