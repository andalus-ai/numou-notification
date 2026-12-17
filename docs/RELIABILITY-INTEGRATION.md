# N3 — Reliability Integration

## Current implementation

Numou Core PR [#2185](https://github.com/andalus-ai/numu/pull/2185) introduced the canonical `JdbcOutboxAppendPort` and `JdbcOutboxAppender` for appending to the shared `platform_outbox` table using a caller-owned JDBC connection. The appender does not commit, roll back, close, or change auto-commit.

Notification now uses that SPI in `JdbcNotificationRepository.createIfAbsent`:

1. Begin one JDBC transaction.
2. Insert the inbox row using the recipient-scoped idempotency constraint.
3. Read back and validate the canonical notification.
4. Only when this transaction inserted the row, append one versioned `notification.created` event through the canonical Reliability port on the same connection.
5. Commit both writes together; any SQL/runtime failure rolls back both.

The event ID and outbox entry ID are the stable notification ID. A duplicate request returns the canonical inbox row and does not append another event. The payload is intentionally content-free: notification ID, tenant ID, recipient ID, type, and creation timestamp. It excludes title, body, device tokens, and provider credentials.

## Host integration requirements

- The host must provide a CDI bean implementing `JdbcOutboxAppendPort`, backed by Numou Core's `JdbcOutboxAppender`. Do not implement a local SQL writer or best-effort fallback.
- The outbox appender and Notification `DataSource` must target the same PostgreSQL database. The supplied connection must be the one used for the inbox transaction.
- Register `NotificationCreatedEvent` for `notification.created` in the host's canonical `EventTypeRegistry` so the relay can deserialize the event.
- Apply the canonical Reliability migrations (including `platform_outbox`) in the same database before enabling notification creation.
- Do not add another outbox table, serializer, relay, Kafka publisher, or broker dependency to Notification.

## What remains incomplete

Notification's per-device `NotificationDeliveryJob` queue remains distinct from the business-event outbox. The current application still has a crash window between inbox creation and per-device job enqueue. This PR does not claim to close that gap: a durable local fan-out request/worker must be added so delivery can recover without replaying the originating HTTP request.

The event append is transactional, but end-to-end delivery is at-least-once. Consumers must use Numou Reliability inbox/idempotency contracts. The host must not enable the composition without a functioning canonical append port.

## Validation and acceptance

- PostgreSQL repository tests use a transaction-aware test port to verify one event for concurrent/idempotent creation and rollback of both writes when append fails.
- Numou Core PR #2185 separately adds PostgreSQL Testcontainers tests for caller commit visibility, rollback, and preservation of caller transaction state.
- CI must run both test suites on a Docker-capable runner. These tests have not been executed in this editing environment.
- Remaining N3 gates: durable fan-out request and recovery worker; process restart/failure-injection; multi-worker lease/recovery; audited dead-letter replay; host relay registration/round-trip test; tenant-isolation and payload-contract verification.

Never describe N3 as fully complete until these remaining gates pass.
