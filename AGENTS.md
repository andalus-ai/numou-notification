# AGENTS.md — Numou Notification

## Mission
Build a reusable, provider-neutral notification capability for Numou products and standalone deployments. Notification owns notification intent, routing, persisted inbox state, preferences, templates, and delivery orchestration. It does not own business workflows, messaging conversations, identity, tenancy, or the platform event bus.

## Architecture rules
- Preserve the dependency direction: domain -> application -> ports/SPI; adapters depend inward.
- Keep domain and application modules free of Quarkus, Jakarta, provider SDK, database, and transport dependencies.
- Keep provider-specific behavior behind provider SPIs. Provider modules are optional and independently selectable.
- Reuse Numou Foundation, Identity, Tenant, Event, Reliability, and Security contracts. Do not create competing identifiers, tenant context, event buses, or shared primitives.
- Do not introduce business-domain dependencies for CRM, Commerce, Finance, Workforce, Logistics, Social, Support, or other consumers.
- Treat the persisted inbox as the user-visible source of truth. Push/email/SMS are delivery channels, not the canonical notification record.
- Model logical notification state separately from per-recipient and per-channel delivery attempts.
- Enforce tenant scope in every repository query and authorization decision. Never trust a client-supplied tenant identifier.
- Use idempotent command/event handling and durable outbox/inbox patterns. Never claim exactly-once delivery; design for at-least-once processing.
- Keep provider credentials and device tokens out of logs and encrypt secrets/tokens at rest using host-managed key contracts.
- Make optional capabilities explicit; do not make Kafka, a specific push vendor, or a specific messaging provider mandatory.

## Quarkus 4 and Java baseline
- Target Quarkus 4.x and Java 21 minimum. Prefer the Quarkus 4.0.x patch selected by the shared Numou framework BOM; do not independently pin Quarkus extensions in leaf modules.
- Quarkus platform version and compiler baseline are owned by the shared `numou-framework` parent. Coordinate parent/BOM changes with the platform repository rather than shadowing its properties in this capability.
- Audit Quarkus 4 breaking changes before changing APIs: Jackson 3, Hibernate ORM 8 / Jakarta Persistence 4, CDI 5, Jakarta REST 4, Vert.x 5, and observability defaults.
- Keep provider-only Jackson dependencies isolated. Do not expose Jackson implementation types in domain/application APIs.
- Do not mix `javax.*` and `jakarta.*` APIs. Use the Jakarta namespace for supported EE APIs.
- Run the complete Maven reactor and integration tests on Java 21 after the parent platform is upgraded.

## Delivery and reliability invariants
- Persist notification intent before attempting external delivery.
- Use stable idempotency keys scoped by tenant and logical delivery.
- Persist attempts, provider outcomes, retry scheduling, and terminal failures.
- Retry only transient failures; classify permanent failures and invalid destinations.
- Use bounded exponential backoff with jitter, attempt limits, delivery expiry, and dead-letter handling.
- Workers must use leases/claims safe under concurrent execution and recover after process termination.
- Manual replay must preserve audit history and must not create duplicate logical notifications.
- Cancellation and preference changes must define behavior for already queued and in-flight deliveries.

## API and data rules
- Version public API and event contracts; document compatibility and deprecation.
- Use pagination for inbox/history endpoints and bounded batch sizes for fan-out.
- Validate template variables and destination/channel compatibility before enqueueing.
- Store timestamps as instants; apply user/tenant timezone only when evaluating schedules and quiet hours.
- Keep payloads minimal and avoid sensitive content in push previews by default.
- Make read, unread, archive, dismiss, expiry, and action semantics explicit.

## Tests and quality gates
- Add domain tests for lifecycle and policy invariants.
- Add application tests for idempotency, retry classification, scheduling, and partial channel failures.
- Add PostgreSQL integration tests for tenant isolation, migrations, leases, outbox and concurrent claims.
- Add adapter tests for authentication, authorization, validation and serialization.
- Add provider contract tests with deterministic fakes; never require live vendor credentials in CI.
- Test Quarkus 4 startup and REST endpoints on Java 21; add native-image tests only where the module promises native support.
- Do not claim a build or test passed unless it was executed and the result was observed.
- Keep CI reproducible and use one cohesive PR per milestone.

## Documentation
Update README and the relevant capability document whenever module boundaries, public contracts, configuration, migrations, or operational behavior change. Keep README as an entry point; place detailed guidance under `docs/`.
