# N3 — Durable fan-out request and routing contract

## Decision

The notification inbox row and the Reliability `notification.created` event are already committed atomically by `JdbcNotificationRepository.createIfAbsent`. Per-device delivery jobs remain a separate, provider-specific queue.

The missing recovery point is the gap between inbox commit and `NotificationDeliveryEnqueuer.enqueue`. Close it with a **fan-out request** persisted in the same JDBC transaction as the inbox row and business-event outbox append. Do not turn the Reliability outbox into a push queue and do not add a second generic event bus.

## Existing routing contract

The current `NotificationDeliveryEnqueuer` accepts an explicit provider code and creates one idempotent job per active device. `NotificationDeliveryJob` persists that provider code, so queued jobs retain provider affinity across deployments.

There is not yet a canonical provider/channel routing policy, preference snapshot, or provider-selection port in the Notification application contract. The creation API currently accepts notification content and idempotency data, not a delivery route. Therefore the fan-out worker must not guess a provider, silently select the first configured provider, or derive routing from device iteration order.

## Required route-resolution contract

Before production fan-out is enabled, add a host-supplied, framework-neutral route resolver with these properties:

- Input is the persisted notification plus the tenant/recipient scope; no client-supplied provider is trusted.
- Output is a bounded, deterministic set of eligible delivery routes. Each route contains a provider code and the policy/version identifier used to select it.
- Resolution applies tenant policy, recipient/channel preferences, device capability, quiet hours, and provider availability according to explicit policy. Missing or ambiguous policy fails closed and is observable; it must not invent a default.
- The resolver is idempotent for the same notification and policy snapshot. If policy is intentionally re-evaluated, that behavior is explicit and audited.
- Provider codes are validated against configured provider adapters before delivery jobs are created.
- The route result contains no device token or provider credential.

## Fan-out request lifecycle

Persist one request per canonical notification, unique on `(tenant_id, notification_id)`:

- `PENDING`: committed with the inbox row and required Reliability outbox event.
- `IN_FLIGHT`: claimed by one worker with an opaque lease token and expiry.
- `COMPLETED`: all eligible delivery jobs have been idempotently enqueued; zero eligible routes is a valid completed outcome only when the resolver explicitly returns an empty eligible set.
- `RETRY_WAIT`: transient resolver or persistence failure with bounded next-attempt time.
- `DEAD`: exhausted/permanent routing failure, with a safe bounded reason code and operator-visible audit metadata.

The request stores only identifiers, state, attempt count, timestamps, lease fields, safe failure code, and the resolved policy version/snapshot reference needed for deterministic recovery. It must not duplicate notification body/title, tokens, or secrets.

## Worker and concurrency invariants

- Claim bounded batches in PostgreSQL using `FOR UPDATE SKIP LOCKED`.
- Every claim gets a fresh fencing token. Completion/retry/dead transitions require tenant, request ID, IN_FLIGHT state, and the exact token.
- Expired leases are reclaimable after process termination.
- The worker reads the canonical notification under tenant/recipient scope and invokes the route resolver.
- It delegates job creation to the existing `NotificationDeliveryEnqueuer`; it does not write delivery-job rows itself.
- Delivery-job idempotency remains stable per tenant, notification, device, and provider. Re-running fan-out cannot create duplicate logical deliveries.
- Mark the request complete only after all eligible job enqueues succeed. Partial progress is safe because job enqueue is idempotent.
- A worker crash after job creation but before request completion causes a retry; existing jobs are returned as canonical rows and are not duplicated.
- Stale workers cannot complete or retry a request after another worker has reclaimed it.

## Transaction boundary

Extend the existing notification creation transaction to insert the fan-out request only when the inbox insert wins. The Reliability outbox append and fan-out request must use that same connection before commit. A duplicate inbox request must not create a second fan-out request or event.

This guarantees durable intent, not atomic creation of all per-device jobs. Per-device jobs are materialized asynchronously and idempotently by the fan-out worker.

## Operational and replay requirements

- Record count-only/request-ID audit metadata for attempts, completion, exhaustion, and manual replay.
- Manual replay requires operator authorization, tenant scope, a reason, and a new audit entry. It must not erase prior failure history or change the logical request identity.
- Bound batch size, attempt count, resolver execution time, and retry delay.
- Expose pending age, expired leases, retry/dead counts, and route-resolution failures without logging notification content or secrets.
- Test tenant isolation, two-worker contention, stale fencing tokens, process restart, partial enqueue followed by retry, empty routes, resolver failure, and manual replay.
- Run PostgreSQL Testcontainers tests on Docker-capable CI.

## Implementation gate

Do not implement a default provider or enable automatic fan-out until the route-resolution contract has a host implementation and tests. The next code milestone is the application route SPI plus fan-out request domain/persistence contract, followed by atomic creation wiring and the recoverable worker. Keep this sequence in one cohesive PR when the existing module contracts can support it.
