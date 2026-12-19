# AGENTS.md — Numou Notification

## Mission
Build a reusable, provider-neutral notification capability for Numou products and standalone deployments. Notification owns notification intent, routing, persisted inbox state, preferences, templates, and delivery orchestration. It does not own business workflows, messaging conversations, identity, tenancy, or the platform event bus.

## Architecture rules
- Preserve dependency direction: domain -> application -> ports/SPI; adapters depend inward.
- Keep domain/application free of Quarkus, Jakarta, provider SDK, database, and transport dependencies. Maintain Maven Enforcer architecture guards.
- Keep provider-specific behavior behind optional provider SPIs.
- Reuse Numou Foundation, Identity, Tenant, Event, Reliability, and Security contracts. Do not create competing identifiers, tenant context, event buses, or shared primitives.
- Keep the persisted inbox as the user-visible source of truth. Delivery channels are not canonical notification records.
- Enforce tenant scope in every repository query and authorization decision.
- Design for at-least-once processing; never claim exactly-once delivery.
- Keep provider credentials and device tokens out of logs; encrypt secrets/tokens at rest with host-managed keys.

## Quarkus 4 and Java baseline
- Target Numou Core Quarkus 4.0.2 and Java 21.
- Inherit `tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT`, not the Core reactor aggregator.
- Audit Quarkus 4 compatibility before changing APIs. Do not mix `javax.*` and `jakarta.*`.
- Never claim build/test success unless executed and observed.

## Reliability invariants
- Inbox creation appends `notification.created` through Numou Reliability's `JdbcOutboxAppendPort` on the exact same JDBC connection and transaction.
- Host supplies the canonical appender bean, event registry entry, and shared `platform_outbox` migration.
- Keep business-event outbox separate from Notification's provider-specific delivery jobs.
- Persist a durable fan-out request in the inbox/outbox transaction; it is an internal delivery-workflow record, not a second platform outbox.
- Do not enable fan-out until a host-supplied deterministic route resolver exists. Never guess a default provider or select one based on iteration order.
- The application route resolver contract accepts only tenant/recipient/notification identifiers and notification type; it does not expose notification body, title, tokens, or credentials to routing policy.
- Route results carry a bounded policy version and at most 16 unique provider routes, explicitly ordered by priority then provider code. An empty result means policy successfully selected no routes; resolver failure must be thrown and retried, never converted to an empty result.
- Fan-out delegates per-device job creation to the existing `NotificationDeliveryEnqueuer`; it must not duplicate delivery-job persistence logic.
- Fan-out requests use bounded `FOR UPDATE SKIP LOCKED` claims, expiring leases, fresh fencing tokens, tenant-scoped transitions, bounded retries, and audited dead-letter replay.
- Partial job creation must be safe: delivery-job enqueue remains idempotent by tenant, notification, device, and provider.
- Changing routing policy/re-resolving routes must be explicit and versioned; preserve provider affinity on already-created delivery jobs.
- Never log notification content, device tokens, ciphertext, credentials, or raw provider exceptions.

## Push-token cryptography
- Use AES-GCM with fresh 96-bit nonce and 128-bit authentication tag.
- Bind ciphertext to tenant and recipient using versioned AAD.
- Production keys belong in host KMS/secret manager; never store key bytes in source, database, logs, or exceptions.
- Active-key switch alone is not key rotation; require bounded ciphertext re-encryption and backup/PITR retirement gates.
- Existing `LegacyPushTokenMigrator` handles plaintext legacy rows only, not ciphertext rotation.

## Tests and quality gates
- Domain/application tests cover state transitions, idempotency, retry classification, and routing.
- PostgreSQL Testcontainers cover tenant isolation, concurrent claims, fencing, rollback, restart recovery, partial fan-out progress, and key rotation.
- Docker-capable CI is required for integration suites.
- Test Quarkus 4 startup and REST endpoints on Java 21.
- Keep one cohesive PR per milestone.

## Documentation
Update README and relevant capability docs when contracts, migrations, configuration, or operations change. Keep detailed guidance under `docs/`.
