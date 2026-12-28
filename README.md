# Numou Notification

Reusable, provider-neutral notification and inbox capability for Numou products and standalone services.

## Responsibility

Notification owns notification intent, recipient resolution through platform contracts, routing, templates, user preferences, a persistent inbox, and delivery orchestration. It integrates with Numou Event/Reliability, Identity, Tenant, and Security capabilities; it does not replace them.

The persistent inbox is the canonical user-visible record. Push, email, SMS, WhatsApp, and realtime transports are delivery channels. A channel is distinct from its provider implementation; multiple optional providers may implement the same channel.

## Modules

| Module | Responsibility |
|---|---|
| notification-domain | Domain model and invariants; framework-independent |
| notification-application | Use cases, orchestration, and ports |
| notification-persistence-jdbc | JDBC persistence and PostgreSQL integration |
| notification-provider-http | Optional HTTP-based provider implementations |
| notification-adapter-quarkus | Quarkus REST, CDI, security and validation boundary |
| notification-adapter-quarkus-jdbc | Quarkus/JDBC composition |
| notification-adapter-numou-security | Integration with host Numou security contracts |
| notification-adapter-social-graph | Optional social-graph recipient resolution |

Provider adapters must remain optional. Do not add vendor SDKs to domain or application modules.

## Platform baseline

- Target: Quarkus 4.0.2, Java 21 minimum, aligned with Numou Core.
- The canonical shared build parent is tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT, maintained at [numu/core/parent/pom.xml](https://github.com/andalus-ai/numu/blob/main/core/parent/pom.xml).
- Numou Core's core/pom.xml is the numou-framework aggregator, not the shared build parent. It also declares Quarkus 4.0.2 and Java 21.
- The Notification root POM inherits numou-parent directly and uses ../numu/core/parent/pom.xml as a local sibling-checkout path. When that checkout is absent, Maven must resolve the parent from the configured artifact repository.
- Do not independently pin Quarkus extensions or create another platform BOM in this capability.
- Audit Jackson 3, Jakarta/CDI, Vert.x 5, JDBC and observability compatibility before claiming the migration complete.

## Architecture and engineering guidance

- [Architecture](docs/ARCHITECTURE.md)
- [Channel and Provider Architecture](docs/CHANNEL-PROVIDER-ARCHITECTURE.md)
- [Optional Messaging Integration Contract](docs/MESSAGING-INTEGRATION.md)
- [Quarkus 4 migration](docs/QUARKUS-4-MIGRATION.md)
- [Roadmap](docs/ROADMAP.md)
- [Engineering rules](AGENTS.md)

## Reliability principles

- Durable notification intent before external delivery.
- At-least-once processing with idempotency; no exactly-once delivery claims.
- Per-channel delivery state, attempts, bounded retries, dead-letter handling, and auditable replay.
- Tenant isolation enforced at repository and authorization boundaries.
- Provider credentials and device tokens protected by host-managed secrets/key services.
- Provider acceptance, delivery, and read observations remain distinct.

## Build

Use Java 21 or newer. For a local multi-repository workspace, check out numu beside numou-notification; the root POM's relative parent path then resolves to ../numu/core/parent/pom.xml. For an isolated checkout, ensure tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT has been published to and is resolvable from the configured Maven repository (GitHub Packages).
