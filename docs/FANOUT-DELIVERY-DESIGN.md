# N3 — Durable fan-out request and routing contract

## Decision

The notification inbox row, the Reliability `notification.created` event, and one durable fan-out request are committed atomically by `JdbcNotificationRepository.createIfAbsent`. The fan-out request is an internal delivery-workflow record, not a second platform outbox. Per-device delivery jobs remain the existing provider-specific queue.

## Durable request persistence

- `notification_fanout_request` is unique on `(tenant_id, notification_id)` and has a composite foreign key to the inbox row's tenant/recipient scope.
- The request ID is the canonical notification ID. A request is inserted only when the inbox insert wins, on the same JDBC connection and transaction as the Reliability outbox append.
- PostgreSQL claims bounded batches with `FOR UPDATE SKIP LOCKED`; expired leases are reclaimable.
- Completion, retry, and dead-letter transitions require matching tenant, request ID, IN_FLIGHT state, and lease token.
- The request stores identifiers and workflow metadata only. It does not duplicate notification body/title, device tokens, or credentials.

## Deterministic route snapshot

The host supplies a framework-neutral `NotificationDeliveryRouteResolver`. Its input is tenant, recipient, notification ID, and notification type. It returns at most 16 unique provider routes, deterministically ordered by priority then provider code, plus a policy version. An explicit empty route list is a successful no-channel decision; resolver failure is an exception and is retried.

Before any delivery job is created, the worker persists `route_resolved=true`, the policy version, and the exact provider-code list under the active lease. This closes a subtle partial-progress gap: if the worker enqueues some jobs and then crashes, a retry reads the stored snapshot and does not re-run a potentially changed policy. Route snapshots remain immutable during ordinary retries.

A provider code not present in the host's configured provider-code set fails closed before any job is enqueued. No default provider or adapter registration-order fallback exists.

## Recoverable worker

- The host explicitly invokes `NotificationFanoutWorker.processBatch()` from its scheduler; the capability does not install an implicit scheduler.
- The worker reads the canonical notification using tenant and recipient scope.
- It persists the route snapshot before delegating to `NotificationDeliveryEnqueuer`.
- The enqueuer creates idempotent per-device jobs. It does not send provider traffic, and the fan-out worker does not write delivery-job rows directly.
- A partial enqueue failure schedules a bounded retry. Existing jobs are safely returned as canonical rows on replay because their idempotency key includes notification, device, and provider.
- Retry backoff and maximum attempts are constructor-configured and bounded. Resolver and enqueue exceptions are converted to safe reason codes; raw exception details are not persisted.
- Completion, retry, and dead-letter transitions are fenced by the current tenant-scoped lease token.

## Remaining host integration

Production fan-out remains disabled until the host supplies its actual tenant/recipient policy resolver, configured provider-code set, and scheduler. The host must also validate the canonical Reliability appender/event registry and run end-to-end provider delivery tests. Operator-authorized dead-letter inspection, replay, and explicit policy re-evaluation remain future work.
The notification inbox row, the Reliability `notification.created` event, and one durable fan-out request are committed atomically by `JdbcNotificationRepository.createIfAbsent`. Per-device delivery jobs remain a separate, provider-specific queue.

The fan-out request is an internal delivery-workflow record, not a second platform outbox. It stores identifiers and workflow metadata only; notification content, tokens, and credentials remain in their canonical stores.

## Implemented persistence boundary

- `notification_fanout_request` is unique on `(tenant_id, notification_id)` and has a composite foreign key to the inbox row's tenant/recipient scope.
- The request ID is the canonical notification ID, making creation deterministic and duplicate-safe.
- A request is inserted only when the inbox insert wins. The insert runs on the same JDBC connection and transaction as the canonical Reliability outbox append. Failure of either append rolls back inbox, outbox, and fan-out intent together.
- The JDBC repository claims bounded batches using PostgreSQL `FOR UPDATE SKIP LOCKED`, and reclaims expired leases.
- Every claim receives the caller-supplied fresh lease token. Completion, retry, and dead-letter transitions require matching tenant, request ID, IN_FLIGHT state, and token.
- Retry time and safe failure code are persisted. Completed and dead-lettered requests are terminal for normal claiming.
- The Quarkus JDBC composition exposes the repository; the host still owns the DataSource and canonical Reliability appender.

The PostgreSQL Testcontainers suite covers multi-worker claim exclusivity, lease expiry/reclaim, stale-token rejection, tenant-scope rejection, retry due-time, and terminal dead-letter behavior. CI execution evidence is tracked on the pull request.

## Existing routing contract

The current `NotificationDeliveryEnqueuer` accepts an explicit provider code and creates one idempotent job per active device. `NotificationDeliveryJob` persists that provider code, so queued jobs retain provider affinity across deployments.

The framework-neutral `NotificationDeliveryRouteResolver` port is host-owned. Its input is scoped to tenant, recipient, notification ID, and notification type; output is bounded, deterministic, and versioned. It never receives notification body/title, device tokens, or provider credentials. An explicit empty result means policy evaluated successfully and selected no routes; resolver failure must throw so a future worker can retry.

There is not yet a production host route policy. The Notification core must not guess a provider, silently select the first configured provider, or derive routing from device iteration order.

## Worker and concurrency invariants

- The worker reads the canonical notification under tenant/recipient scope and invokes the host route resolver.
- It validates every provider code against configured provider adapters.
- It delegates per-device job creation to the existing `NotificationDeliveryEnqueuer`; it does not write delivery-job rows itself.
- Delivery-job idempotency remains stable per tenant, notification, device, and provider. Re-running fan-out cannot create duplicate logical deliveries.
- Mark the request complete only after all eligible job enqueues succeed. Partial progress is safe because job enqueue is idempotent.
- A worker crash after job creation but before request completion causes a retry; existing jobs are returned as canonical rows and are not duplicated.
- Stale workers cannot complete or retry a request after another worker has reclaimed it.
- Retry limits, backoff, resolver timeout, audit events, metrics, and operator replay must be explicit and bounded.

## Operational and replay requirements

- Record count-only/request-ID audit metadata for attempts, completion, exhaustion, and manual replay.
- Manual replay requires operator authorization, tenant scope, a reason, and a new audit entry. It must not erase prior failure history or change the logical request identity.
- Expose pending age, expired leases, retry/dead counts, and route-resolution failures without logging notification content or secrets.
- End-to-end tests must cover partial enqueue followed by retry, empty routes, resolver failure, restart recovery, and tenant isolation.
- Run PostgreSQL Testcontainers tests on Docker-capable CI.

## Remaining implementation gate

Do not enable automatic fan-out until a production host route resolver and worker are wired and tested. The durable request schema, atomic insertion, repository, and basic lease lifecycle are implemented; the next code milestone is the recoverable worker that reuses the existing delivery enqueuer without duplicating provider delivery persistence.
