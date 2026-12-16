# N3 — Reliability Integration Decision

## Status

Architecture decision recorded. Implementation is gated on a transaction-compatible integration between Notification's JDBC persistence and Numou Reliability's current PostgreSQL outbox adapter.

## Existing Notification behavior

- `NotificationService.create` persists the inbox record through `NotificationRepository.createIfAbsent`.
- `NotificationDeliveryEnqueuer.enqueue` separately reads active devices and persists one idempotent `NotificationDeliveryJob` per device.
- `NotificationDeliveryWorker` claims due jobs using bounded leases and UUID fencing tokens, dispatches by persisted provider code, and persists delivered/retry/dead/suppressed outcomes.
- The JDBC repositories obtain their own `DataSource` connections. Inbox creation and delivery-job enqueue are not one transaction.

A crash after inbox persistence but before delivery-job enqueue can leave a visible inbox notification without a corresponding delivery attempt. Retrying the original command is not sufficient unless enqueue is guaranteed to run on every idempotent replay.

## Canonical Numou Reliability contracts inspected

The canonical source is Numou Core in `andalus-ai/numu/core/reliability`:

- `numou-reliability-api`: `OutboxEntry`, `OutboxClaim`, failure and retry contracts.
- `numou-reliability-spi`: `OutboxStorePort` and `OutboxRelayPort`.
- `numou-reliability-adapter`: PostgreSQL `PgOutboxStore`, relay scheduler, serialization, and shared `platform_outbox` migrations.
- The shared table is `platform_outbox`; Notification must not create a second platform outbox or implement its own broker relay.

The Reliability outbox is for business events. Notification's per-device delivery jobs remain a local delivery work queue because they carry provider affinity, device scope, provider attempts, and push-specific outcomes. Do not replace them with generic outbox entries.

## Transaction compatibility finding

Notification persistence is blocking JDBC (`javax.sql.DataSource`) and uses independent JDBC connections. The current Reliability `PgOutboxStore.append` obtains the active Hibernate Reactive Panache session (`Panache.getSession()`); its relay claim path uses the reactive PostgreSQL `Pool`.

Calling `OutboxStorePort.append` after a JDBC commit creates a dual-write gap. Calling it before the JDBC commit without a proven shared transaction does not make the writes atomic. Directly inserting into `platform_outbox` from Notification would bypass the canonical Reliability contract and duplicate its serialization/persistence responsibilities.

**Decision:** do not wire the current `OutboxStorePort` into the JDBC service as if it were transactional. Do not publish `notification.created` best-effort and call it durable.

## Required integration design

Before production outbox wiring, choose and implement one transaction model:

1. **Preferred if supported by the platform:** a Reliability-owned transaction-aware append contract that participates in the exact transaction used by Notification inbox and delivery-job writes. The platform adapter must prove both writes enlist in the same PostgreSQL transaction; a shared database URL alone is insufficient.
2. **Alternative:** move Notification persistence composition to the same supported reactive transaction model as the canonical Reliability adapter, with inbox, fan-out intent, and outbox writes enlisted in one transaction. Do not mix blocking JDBC connections with a reactive transaction and assume atomicity.

Do not add a local `platform_outbox` schema, SQL writer, serializer, Kafka publisher, or relay in this repository.

## Event contract boundary

Once atomic append is available, publish a versioned, tenant-scoped business event for downstream capabilities (for example, `notification.created`). Keep its payload minimal: notification ID, tenant ID, recipient/party ID only where authorized and required, notification type, creation timestamp, and correlation/causation metadata.

Never put notification title/body, device tokens, provider credentials, or other message content/secrets into the shared event payload by default. The persisted inbox remains the user-visible source of truth.

Use stable event identity derived from the canonical notification identity/idempotency decision so retries do not create duplicate downstream effects. Consumers must use Numou Reliability inbox/idempotency contracts; delivery remains at-least-once.

## Local delivery durability requirements

- Inbox intent and a durable fan-out trigger must be committed together.
- Fan-out must be retryable after process termination without relying on an HTTP request replay.
- Per-device job creation remains idempotent by tenant and logical delivery identity.
- Expired leases are reclaimable and stale workers cannot commit outcomes.
- Permanent failures do not retry; transient failures use bounded backoff and jitter.
- Exhausted jobs are inspectable and replay is audited, fenced, and idempotent.
- Expiry/cancellation and preference changes define behavior for pending and in-flight jobs.

## Acceptance gates

- Demonstrate one PostgreSQL transaction containing inbox persistence, durable fan-out intent, and the Reliability outbox append where a business event is required.
- Inject process failure before commit and after commit; verify rollback or recoverable pending work respectively.
- Replay the same command/event concurrently and prove one logical notification and one logical device delivery per idempotency scope.
- Run multi-worker lease/recovery tests against PostgreSQL.
- Verify tenant isolation and ensure event payloads contain no notification content or device secrets.
- Test the canonical relay and Notification worker independently; local delivery queue tests must not require Kafka.

Until these gates pass, describe the outbox integration as pending rather than complete.