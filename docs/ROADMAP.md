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
- [x] Define the versioned, minimal notification.created event and stable event identity.
- [ ] Wire the host canonical appender bean and event registry; verify relay round-trip.
- [x] Specify durable fan-out lifecycle, routing, lease/fencing, and recovery invariants.
- [x] Add the framework-neutral host-owned route-resolution port.
- [x] Add fan-out request domain state, application port, PostgreSQL migration, and JDBC repository.
- [x] Insert fan-out intent atomically with inbox and Reliability outbox writes.
- [x] Add fenced persistence of the immutable provider-route snapshot before job materialization.
- [x] Add the recoverable application worker with bounded retry/backoff and configured-provider validation.
- [x] Reuse the existing NotificationDeliveryEnqueuer for per-device job creation.
- [x] Add application and PostgreSQL tests for route snapshot reuse, partial progress, concurrent claims, lease recovery, and fencing (GitHub Actions run #50457648589 passed).
- [ ] Supply production tenant/recipient route policy and configured provider codes from a real host.
- [ ] Wire an explicit host scheduler and verify Quarkus 4 startup/composition.
- [ ] Verify end-to-end resolver failure, restart recovery, and full provider delivery in host integration tests.

## N3-O — Fan-out operator operations
- [x] Audit current dead-letter state, lease fencing, route snapshot, and host security context.
- [x] Specify tenant-scoped dead-letter inspection and replay authorization contract.
- [x] Specify append-only replay audit and same-transaction state/audit invariant.
- [x] Add framework-neutral verified operator-context and host-authorization ports (host implementations remain required).
- [x] Implement tenant-bound, metadata-only keyset-paginated dead-letter repository queries.
- [x] Implement tenant-scoped idempotent DEAD-to-PENDING replay preserving the immutable route snapshot.
- [x] Persist append-only replay audit metadata atomically with the DEAD-to-PENDING transition.
- [x] Add application authorization/cursor tests and PostgreSQL replay idempotency/concurrency/rollback tests (CI execution pending).
- [ ] Add host-backed Quarkus authorization and HTTP endpoint composition; keep endpoints unavailable until verified host implementations are supplied.
- [ ] Keep route re-evaluation deferred until partial delivery reconciliation exists.

See N3 Reliability Integration, Durable Fan-out Design, and Fan-out Operator Operations.

## N4 — Security and tenancy
- [x] Verify tenant/principal propagation and tenant-scoped persistence.
- [x] AES-GCM push-token protection with owner-bound AAD and versioned key IDs.
- [x] Document safe KMS-backed key rotation.
- [x] Add initial bounded JDBC ciphertext rotator using row locks, owner-scoped conditional updates, dry-run counts, and restart-by-rescan behavior.
- [x] Add PostgreSQL Testcontainers coverage for bounded batches, dry-run non-mutation, successful key change, idempotent reruns, and missing-key rollback (CI execution pending).
- [x] Add a PostgreSQL Testcontainers test for concurrent workers claiming disjoint batches (CI execution pending).
- [ ] Add concurrent-refresh race coverage, persistent quarantine, operator audit, scheduler wiring, and remote-KMS-safe transaction handling.
- [ ] Verify tenant isolation and encrypted-token access through PostgreSQL tests.
- [ ] Complete provider-credential rotation, redaction, and administrative audit.
- [x] Strengthen the operational key-rotation contract and document backup/PITR retirement gates.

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
