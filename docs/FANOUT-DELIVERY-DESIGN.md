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
