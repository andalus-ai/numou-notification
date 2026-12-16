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
- Make optional capabilities explicit; do not make Kafka, a specific push vendor, or a specific messaging provider mandatory.

## Quarkus 4 and Java baseline
- Target the Numou Core platform baseline: Quarkus 4.0.2 and Java 21 minimum.
- The canonical shared build parent is tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT, maintained in andalus-ai/numu at core/parent/pom.xml.
- core/pom.xml in andalus-ai/numu is the numou-framework reactor aggregator; it is not the shared build parent to inherit from in extracted capability repositories.
- Inherit the shared numou-parent directly. Do not independently import another Quarkus BOM, pin Quarkus extensions, or shadow platform/compiler properties in leaf modules.
- Audit Quarkus 4 compatibility before changing APIs: Jackson 3, Hibernate ORM 8 / Jakarta Persistence 4 if ORM is used, CDI 5, Jakarta REST 4, Vert.x 5, and observability defaults.
- Keep provider-only serialization dependencies isolated. Do not expose Jackson implementation types in domain/application APIs.
- Do not mix javax.* and jakarta.* APIs. Use the Jakarta namespace for supported EE APIs.
- Run the complete Maven reactor and integration tests on Java 21; do not claim migration complete based on POM alignment alone.

## Delivery and reliability invariants
- Persist notification intent before attempting external delivery.
- Use stable idempotency keys scoped by tenant and logical delivery.
- Persist attempts, provider outcomes, retry scheduling, and terminal failures.
- Retry only transient failures; classify permanent failures and invalid destinations.
- Use bounded exponential backoff with jitter, attempt limits, delivery expiry, and dead-letter handling.
- Workers must use leases/claims safe under concurrent execution and recover after process termination.
- Manual replay must preserve audit history and must not create duplicate logical notifications.
- Cancellation and preference changes must define behavior for already queued and in-flight deliveries.
- Keep Notification's provider-specific delivery jobs separate from Numou Reliability's business-event outbox. Reuse canonical `numou-reliability-api` / `numou-reliability-spi` contracts; never add a second platform outbox, serializer, broker relay, or Kafka dependency here.
- Never claim an outbox write is transactional unless the inbox/job write and outbox append are proven to enlist in the same PostgreSQL transaction. The current Notification JDBC adapters and Reliability reactive Panache adapter are not implicitly transaction-compatible; follow `docs/RELIABILITY-INTEGRATION.md` before implementing this boundary.

## API and data rules
- Version public API and event contracts; document compatibility and deprecation.
- Use pagination for inbox/history endpoints and bounded batch sizes for fan-out.
- Validate template variables and destination/channel compatibility before enqueueing.
- Store timestamps as instants; apply user/tenant timezone only when evaluating schedules and quiet hours.
- Keep payloads minimal and avoid sensitive content in push previews by default.
- Make read, unread, archive, dismiss, expiry, and action semantics explicit.

## Tests and quality gates
- Add domain tests for lifecycle and state transitions.
- Add application tests for idempotency, retry classification, scheduling, and partial channel failures.
- Add PostgreSQL integration tests for tenant isolation, migrations, leases, outbox, concurrent idempotent creation and concurrent claims. Testcontainers may skip these tests when Docker is unavailable; CI must provide a Docker-capable runner for the persistence integration-test job.
- Add adapter tests for authentication, authorization, validation and serialization.
- Add provider contract tests with deterministic fakes; never require live vendor credentials in CI.
- Test Quarkus 4 startup and REST endpoints on Java 21; add native-image tests only where the module promises native support.
- Do not claim a build or test passed unless it was executed and the result was observed.
- Keep CI reproducible and use one cohesive PR per milestone.

## Documentation
Update README and the relevant capability document whenever module boundaries, public contracts, configuration, migrations, or operational behavior change. Keep README as an entry point; place detailed guidance under docs/.