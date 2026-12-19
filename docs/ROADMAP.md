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
- [x] Inventory existing notification, delivery-job, push-device, use-case, and port contracts.
- [x] Specify inbox idempotency, delivery state, lease, tenant, and secret boundaries.
- [x] Add PostgreSQL concurrency and lifecycle tests (execution evidence tracked in CI).
- [x] Add Maven Enforcer dependency-boundary checks.
- [ ] Review recipient/channel value objects after routing and preference policy is finalized.

## N3 — Durable delivery and Reliability integration
- [x] Integrate canonical Reliability JDBC append SPI in the same transaction as a newly inserted inbox row.
- [x] Define the versioned, minimal `notification.created` event and stable event identity.
- [x] Add PostgreSQL tests for idempotent event creation and rollback on append failure.
- [ ] Wire the host canonical appender bean and event registry; verify relay round-trip.
- [x] Specify the durable fan-out request lifecycle, routing contract, lease/fencing rules, and recovery invariants.
- [x] Add the framework-neutral host-owned route-resolution port with bounded, deterministic route results.
- [ ] Add and validate a production host route resolver; do not invent a default provider.
- [ ] Persist fan-out intent atomically with inbox and Reliability outbox writes.
- [ ] Implement recoverable fan-out worker reusing the existing delivery enqueuer.
- [ ] Add PostgreSQL restart, multi-worker, partial-progress, stale-lease, tenant-isolation, and failure-injection tests.
- [ ] Add dead-letter inspection and audited, idempotent replay for fan-out requests and delivery jobs.

See [N3 Reliability Integration](RELIABILITY-INTEGRATION.md) and [Durable Fan-out Design](FANOUT-DELIVERY-DESIGN.md).

## N4 — Security and tenancy
- [x] Verify tenant/principal propagation and tenant-scoped persistence.
- [x] AES-GCM push-token protection with owner-bound AAD and versioned key IDs.
- [x] Document safe KMS-backed key rotation.
- [ ] Implement bounded ciphertext key-rotation worker.
- [ ] Verify tenant isolation and encrypted-token access through PostgreSQL tests.
- [ ] Complete provider-credential rotation, redaction, and administrative audit.

## N5 — Persistent inbox
- [ ] Inbox listing, pagination, unread count, and filters.
- [ ] Read/unread, archive, dismiss, save, and action semantics.
- [ ] Grouping and retention/expiry policy.
- [ ] Realtime invalidation without replacing durable inbox state.

## N6 — Provider SPI and channel adapters
- [ ] Provider-neutral request/result contracts and capability discovery.
- [ ] Optional FCM/APNs, email, SMS/WhatsApp, and realtime adapters.
- [ ] Provider health, rate limits, idempotency, and circuit breaking.
- [ ] Contract tests with deterministic fakes.

## N7 — Preferences and templates
- [ ] User/tenant/category/channel preferences and subscriptions.
- [ ] Locale fallback, template versioning, preview, and variable validation.
- [ ] Quiet hours, timezone-aware scheduling, and digest.

## N8 — Scale and operations
- [ ] Bounded fan-out, batching, and backpressure.
- [ ] Priority queues and fallback policies.
- [ ] Metrics, tracing, health checks, and delivery analytics.
- [ ] Load, failure-injection, and recovery tests.

## N9 — Developer experience and release
- [ ] Versioned REST/event contracts and SDK examples.
- [ ] Integration guide for Numou capabilities and standalone deployments.
- [ ] Migration/operations runbooks.
- [ ] CI release, dependency, and compatibility checks.
