# Numou Notification Roadmap

## N1 — Architecture and platform alignment
- [x] Document capability ownership and dependency boundaries.
- [x] Add repository engineering rules.
- [x] Verify the canonical numou-parent and Quarkus 4.0.2 / Java 21 baseline in Numou Core.
- [x] Correct Notification root POM inheritance to the shared numou-parent.
- [x] Document the local sibling-checkout and published-parent resolution models.
- [ ] Verify GitHub Packages publication/resolution of numou-parent:0.1.0-SNAPSHOT.
- [ ] Audit all source imports, provider dependencies, tests and CI.
- [ ] Run the full Notification reactor on Java 21 and confirm Quarkus 4.0.2 startup.

## N2 — Domain and application contracts
- [x] Inventory the existing notification, delivery-job, push-device, use-case, and port contracts before adding new models.
- [x] Specify inbox idempotency scope and the current notification read lifecycle.
- [x] Specify delivery-job states, lease invariants, and provider outcome classification.
- [x] Document trust boundaries for authenticated tenant/recipient scope and secret-bearing device tokens.
- [x] Add PostgreSQL concurrency tests for notification idempotency and distinct worker claims (execution still pending).
- [x] Expand domain tests for retry, active/expired lease, delivered, dead and suppressed transitions (execution still pending).
- [ ] Review whether recipient/channel value objects are needed after the channel and preference policy is finalized.
- [x] Add Maven Enforcer dependency-boundary checks to domain and application modules; run validation in CI (execution still pending).

## N3 — Durable delivery and Reliability integration
- [x] Audit the canonical Numou Reliability API/SPI/adapter and the existing Notification delivery queue.
- [x] Record the JDBC-versus-reactive transaction mismatch and prohibit unsafe dual-write integration.
- [x] Integrate the canonical Reliability JDBC append SPI in the same transaction as a newly inserted inbox row.
- [x] Define the versioned, minimal `notification.created` event and stable event identity.
- [x] Add PostgreSQL repository tests for idempotent event creation and rollback on append failure (execution pending).
- [ ] Wire the host's canonical appender bean and event registry; verify relay round-trip.
- [ ] Persist inbox intent, durable fan-out trigger, and required business outbox event atomically.
- [ ] Make per-device fan-out recoverable independently of the originating HTTP request.
- [ ] Add PostgreSQL process crash/restart, multi-worker lease recovery, and failure-injection tests.
- [ ] Add dead-letter inspection and audited, idempotent replay for local delivery jobs.

See [N3 Reliability Integration](RELIABILITY-INTEGRATION.md) for the transaction implementation, host wiring requirements, and remaining acceptance gates.

## N4 — Security and tenancy
- [x] Verified tenant and principal propagation contract and Numou Security bridge.
- [x] Tenant-scoped persistence and recipient authorization paths.
- [x] AES-GCM push-token protection with owner-bound AAD and versioned key IDs.
- [x] Document safe KMS-backed key-rotation sequence and retirement gates.
- [ ] Implement bounded ciphertext key-rotation worker (legacy plaintext migrator is not a substitute).
- [ ] Verify tenant isolation and encrypted-token access through PostgreSQL integration tests.
- [ ] Complete provider-credential rotation, redaction and administrative audit.

## N5 — Persistent inbox
- [ ] Inbox listing, pagination, unread count and filters.
- [ ] Read/unread, archive, dismiss, save and action semantics.
- [ ] Grouping and retention/expiry policy.
- [ ] Realtime invalidation without replacing durable inbox state.

## N6 — Provider SPI and channel adapters
- [ ] Provider-neutral request/result contracts and capability discovery.
- [ ] Optional FCM/APNs, email, SMS/WhatsApp and realtime adapters.
- [ ] Provider health, rate limits, idempotency and circuit breaking.
- [ ] Contract tests with deterministic fakes.

## N7 — Preferences and templates
- [ ] User/tenant/category/channel preferences and subscriptions.
- [ ] Locale fallback, template versioning, preview and variable validation.
- [ ] Quiet hours, timezone-aware scheduling and digest.

## N8 — Scale and operations
- [ ] Bounded fan-out, batching and backpressure.
- [ ] Priority queues and fallback policies.
- [ ] Metrics, tracing, health checks and delivery analytics.
- [ ] Load, failure-injection and recovery tests.

## N9 — Developer experience and release
- Versioned REST/event contracts and SDK examples.
- Integration guide for Numou capabilities and standalone deployments.
- Migration/operations runbooks.
- CI release, dependency and compatibility checks.
