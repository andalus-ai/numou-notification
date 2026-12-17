# AGENTS.md — Numou Notification

## Mission
Build a reusable, provider-neutral notification capability for Numou products and standalone deployments. Notification owns notification intent, routing, persisted inbox state, preferences, templates, and delivery orchestration. It does not own business workflows, messaging conversations, identity, tenancy, or the platform event bus.

## Architecture rules
- Preserve the dependency direction: domain -> application -> ports/SPI; adapters depend inward.
- Keep domain and application modules free of Quarkus, Jakarta, provider SDK, database, and transport dependencies. Their Maven Enforcer `bannedDependencies` rules are executable architecture guards; extend those rules whenever a new adapter/framework dependency family is introduced.
- Keep provider-specific behavior behind provider SPIs. Provider modules are optional and independently selectable.
- Reuse Numou Foundation, Identity, Tenant, Event, Reliability, and Security contracts. Do not create competing identifiers, tenant context, event buses, or shared primitives.
- Do not introduce business-domain dependencies for CRM, Commerce, Finance, Workforce, Logistics, Social, Support, or other consumers.
- Treat the persisted inbox as the user-visible source of truth. Push/email/SMS are delivery channels, not the canonical notification record.
- Model logical notification state separately from per-recipient and per-channel delivery attempts.
- Enforce tenant scope in every repository query and authorization decision. Never trust a client-supplied tenant identifier.
- Use idempotent command/event handling and durable outbox/inbox patterns. Never claim exactly-once delivery; design for at-least-once processing.
- Keep provider credentials and device tokens out of logs and encrypt secrets/tokens at rest using host-managed key contracts.

## Quarkus 4 and Java baseline
- Target Numou Core Quarkus 4.0.2 and Java 21.
- Inherit `tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT` from Numou Core; do not inherit the Core reactor aggregator.
- Audit Quarkus 4 compatibility before changing APIs. Do not mix `javax.*` and `jakarta.*` APIs.
- Do not claim a build or test passed unless it was executed and observed.

## Reliability invariants
- Persist notification intent before external delivery.
- Use stable idempotency keys scoped by tenant and logical delivery.
- Persist attempts, provider outcomes, retry scheduling, and terminal failures.
- Retry only transient failures; classify permanent failures and invalid destinations.
- Use bounded exponential backoff with jitter, attempt limits, delivery expiry, and dead-letter handling.
- Workers must use leases/claims safe under concurrent execution and recover after process termination.
- Manual replay must preserve audit history and must not create duplicate logical notifications.
- Cancellation and preference changes must define behavior for already queued and in-flight deliveries.
- Keep Notification's provider-specific delivery jobs separate from Numou Reliability's business-event outbox. Reuse canonical `numou-reliability-api` / `numou-reliability-spi` contracts; never add a second platform outbox, serializer, broker relay, or Kafka dependency here.
- Notification inbox creation must append its `notification.created` business event through Numou Reliability's `JdbcOutboxAppendPort` using the exact same JDBC connection and transaction. The host must provide the canonical `JdbcOutboxAppender` bean, register `NotificationCreatedEvent` in the canonical event registry, and apply the shared `platform_outbox` migration. Never add a local outbox writer or best-effort fallback.
- The business-event outbox does not replace Notification's per-device delivery queue. A durable local fan-out request/worker is still required; do not claim crash-safe per-device fan-out until that recovery path is implemented and tested.
- Use bounded backoff, attempt limits, delivery expiry, and dead-letter handling.
- Workers use bounded leases and fencing tokens; manual replay preserves audit history.
- Do not create a second outbox or event bus. Integrate with Numou Reliability on the same database transaction; do not append best-effort after commit.

## Push-token cryptography and key operations
- Use authenticated encryption (AES-GCM) with a fresh 96-bit nonce per encryption and 128-bit authentication tag.
- Bind ciphertext to tenant and recipient using the existing versioned AAD contract; do not change AAD without a versioned migration.
- Store only ciphertext and immutable key ID in the encrypted storage shape. Plaintext legacy rows must not be delivered; require approved migration/re-registration.
- Production keys belong in a host-managed KMS/secret manager. Never store key bytes in source, application database, logs, or exception messages.
- Key rotation requires simultaneous historical-key decryption availability, active-key switch, bounded ciphertext re-encryption, count-based verification, backup/PITR retention, and only then retirement. Changing the active key alone is not rotation.
- The existing `LegacyPushTokenMigrator` handles plaintext legacy rows only. Do not describe it as a ciphertext rotation worker.
- Keep key-rotation audit records count-only. Never log tokens, ciphertext, credentials, key bytes, or raw provider exceptions.
- Do not enable delivery where workers cannot decrypt every token they may claim.

## API and data rules
- Version public API and event contracts; document compatibility and deprecation.
- Use pagination for inbox/history endpoints and bounded batch sizes for fan-out.
- Validate template variables and destination/channel compatibility before enqueueing.
- Store timestamps as instants; apply user/tenant timezone only when evaluating schedules and quiet hours.
- Keep payloads minimal and avoid sensitive content in push previews by default.

## Tests and quality gates
- Add domain tests for lifecycle and state transitions.
- Add application tests for idempotency, retry classification, scheduling, and partial channel failures.
- Add PostgreSQL integration tests for tenant isolation, migrations, leases, outbox, encrypted token ownership, key rotation, concurrent idempotent creation and concurrent claims. Docker-capable CI is required.
- Add adapter tests for authentication, authorization, validation and serialization.
- Add provider contract tests with deterministic fakes; never require live vendor credentials in CI.
- Test Quarkus 4 startup and REST endpoints on Java 21.
- Keep CI reproducible and use one cohesive PR per milestone.

## Documentation
Update README and the relevant capability document whenever module boundaries, public contracts, configuration, migrations, or operational behavior change. Keep README as an entry point; place detailed guidance under docs/.