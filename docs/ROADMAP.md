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

## N3 — Durable delivery
- Transactional outbox integration with Numou Reliability.
- Worker claim/lease and crash recovery.
- Retry classification, bounded backoff, jitter, expiry and cancellation.
- Dead-letter handling and audited replay.
- PostgreSQL concurrency and idempotency tests.

## N4 — Security and tenancy
- Verified tenant and principal propagation.
- Tenant-scoped persistence and recipient authorization.
- Encrypted device tokens and provider credentials via host-managed key contracts.
- Credential rotation, redaction and administrative audit.

## N5 — Persistent inbox
- Inbox listing, pagination, unread count and filters.
- Read/unread, archive, dismiss, save and action semantics.
- Grouping and retention/expiry policy.
- Realtime invalidation without replacing durable inbox state.

## N6 — Provider SPI and channel adapters
- Provider-neutral request/result contracts and capability discovery.
- Optional FCM/APNs, email, SMS/WhatsApp and realtime adapters.
- Provider health, rate limits, idempotency and circuit breaking.
- Contract tests with deterministic fakes.

## N7 — Preferences and templates
- User/tenant/category/channel preferences and subscriptions.
- Locale fallback, template versioning, preview and variable validation.
- Quiet hours, timezone-aware scheduling and digest.

## N8 — Scale and operations
- Bounded fan-out, batching and backpressure.
- Priority queues and fallback policies.
- Metrics, tracing, health checks and delivery analytics.
- Load, failure-injection and recovery tests.

## N9 — Developer experience and release
- Versioned REST/event contracts and SDK examples.
- Integration guide for Numou capabilities and standalone deployments.
- Migration/operations runbooks.
- CI release, dependency and compatibility checks.
