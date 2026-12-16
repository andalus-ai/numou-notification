# Notification Domain and Application Contracts

This document describes the contracts currently implemented by the Notification capability. It is intentionally an implementation-aligned baseline, not a promise that every planned feature already exists.

## Ownership

Notification owns the recipient-facing inbox record and the orchestration of delivery attempts. It does not own the business event that caused a notification, user identity, tenant membership, messaging conversations, or provider credentials.

The dependency direction is:

```
host / transport adapters
        |
application use cases and ports
        |
domain records and state transitions
```

The `notification-domain` and `notification-application` modules must remain free of Quarkus, Jakarta, database, transport, and vendor SDK dependencies. Provider and persistence implementations belong in adapter modules.

## Current domain records

### Notification

`Notification` is the durable, recipient-facing inbox item.

- Scope: one tenant and one recipient.
- Identity: notification UUID.
- Content: bounded type, title, body, optional source reference.
- Provenance: optional canonical source actor Party ID from a trusted producer.
- Idempotency: `(tenantId, recipientId, idempotencyKey)`; the repository contract must atomically return the canonical existing record or create one.
- Lifecycle: unread at creation; `markRead` is idempotent and preserves the first read timestamp.
- Time: creation and read timestamps are instants; a read timestamp cannot precede creation.

The current model deliberately does not implement archive, dismiss, save, expiry, action execution, or grouping. Those are separate inbox lifecycle decisions and must not be simulated by overloading `readAt`.

### NotificationDeliveryJob

`NotificationDeliveryJob` represents one recipient/device/provider delivery job. It is separate from the logical inbox notification.

Current states:

| State | Meaning |
| --- | --- |
| `PENDING` | Eligible for initial claim when due |
| `IN_FLIGHT` | Claimed by one worker under a lease token |
| `RETRY_WAIT` | Failed transiently and scheduled for a future attempt |
| `DELIVERED` | Provider accepted the delivery attempt |
| `DEAD` | Terminal provider/policy failure requiring operational handling |
| `SUPPRESSED` | Deliberately not sent by a terminal policy decision |

Allowed transitions are:

```
PENDING ----claim----> IN_FLIGHT
RETRY_WAIT -claim----> IN_FLIGHT
IN_FLIGHT --expired lease + reclaim--> IN_FLIGHT (new token)
IN_FLIGHT --accepted-----------------> DELIVERED
IN_FLIGHT --transient failure--------> RETRY_WAIT
IN_FLIGHT --permanent failure--------> DEAD
IN_FLIGHT --policy suppression-------> SUPPRESSED
```

Invariants:

- Only `IN_FLIGHT` jobs carry a lease token and lease expiry.
- Claim increments the attempt count and requires a due job or an expired prior lease.
- A worker must present the current lease token to complete, retry, dead-letter, or suppress a job.
- Terminal states cannot be claimed again.
- `DELIVERED` requires a delivery timestamp; other states must not carry one.
- Error values are bounded, non-sensitive codes. Provider response bodies, credentials, and raw exception messages do not belong in this field.

The repository/worker implementation must make claim and lease replacement atomic under concurrent workers. The record alone cannot provide that guarantee.

### PushDevice

`PushDevice` is a recipient-owned endpoint in a tenant.

- The raw token is secret material: never expose it in public DTOs or logs.
- Device registration and refresh are timestamp-monotonic.
- Disable is idempotent.
- Public device views expose metadata only.

## Application use cases and ports

- `NotificationService` creates idempotent inbox records, lists a bounded inbox page, and marks an owned notification read.
- `AuthenticatedNotificationApi` derives tenant and recipient scope from `NotificationRequestContext`; callers do not submit those identifiers as authority.
- `NotificationRepository` is tenant- and recipient-scoped. Implementations must enforce uniqueness for notification idempotency transactionally.
- `NotificationDeliveryProvider` is the provider-neutral boundary. Implementations must use bounded network timeouts and return safe error codes.
- `NotificationDeliveryJobRepository`, `NotificationDeliveryPolicy`, and `PushDeviceRepository` isolate durable worker and device concerns.

Lower-level services that accept tenant/recipient identifiers are internal application APIs. Public host adapters should use the authenticated facade or enforce equivalent verified scope before invoking them.

## Error classification

The provider result currently distinguishes:
- accepted: provider accepted the attempt;
- retryable failure: transient failure eligible for bounded retry policy;
- permanent failure: terminal failure for the current destination or request.

The provider adapter must map vendor-specific failures into stable, non-sensitive error codes. The application retry policy owns attempt limits and scheduling. Raw vendor messages must not cross into persisted error fields or logs.

## Explicitly not part of this contract yet

These are roadmap capabilities, not implemented behavior implied by this document:

- User, tenant, category, and channel preferences/subscriptions.
- Templates, locale fallback, template versioning, and variable validation.
- Scheduling, quiet hours, digest, and timezone-aware delivery windows.
- Archive, dismiss, save, unread count, filtering, and retention/expiry.
- Email, SMS/WhatsApp, and realtime channel adapters beyond the providers present in the repository.
- Delivery analytics, operational replay APIs, and administrative audit workflows.

Implement these in their planned milestones. Do not add duplicate identity, tenant, event bus, reliability, or money primitives; consume the canonical Numou contracts where required.

## Compatibility rules

1. Keep domain records immutable and validate invariants at construction and transition boundaries.
2. Preserve existing public constructors or provide an explicit migration when changing record shapes.
3. Treat idempotency scope as part of the public contract; do not silently widen or narrow it.
4. Keep delivery attempt state separate from inbox/read state.
5. Make persistence uniqueness, tenant filtering, and concurrent lease behavior explicit in integration tests.
6. Do not claim exactly-once external delivery. The system must tolerate retries and duplicate provider submissions.
