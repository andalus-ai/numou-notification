# Notification Architecture

## Context and ownership

Notification is a shared capability consumed by Numou business modules. Its responsibility begins when a notification command or subscribed domain event expresses a notification intent.

It owns:
- Logical notification and recipient records.
- Persistent inbox state and user actions.
- Channel selection, routing and fallback policy.
- Templates, localization and rendering policy.
- User/tenant notification preferences and schedules.
- Device endpoint registration metadata.
- Delivery attempts, provider outcomes and operational replay.

It does not own:
- Business events or the platform event bus.
- User identity, tenant lifecycle, authorization policy, or secret/key management.
- Conversations, chat threads, or message history.
- Business workflow state or business-specific notification decisions.

## Dependency boundaries

```text
Numou business capabilities
          |
          v
Notification application API / event handlers
          |
          +--> Notification domain
          |
          +--> Platform ports: Identity, Tenant, Event, Reliability, Security
          |
          +--> Persistence ports
          |
          +--> Provider SPI
                    |
                    +--> Push providers (FCM / APNs)
                    +--> Email providers (SMTP / API)
                    +--> SMS / WhatsApp providers
                    +--> Realtime / in-app adapters
```

Domain and application code must not depend on Quarkus, Jakarta REST, provider SDKs, JDBC, or serialization frameworks. Adapters translate external contracts into application commands and provider requests.

## Lifecycle model

Keep the logical notification lifecycle distinct from each channel delivery lifecycle.

Suggested logical states: `PENDING`, `ACTIVE`, `READ`, `ARCHIVED`, `DISMISSED`, `EXPIRED`, `CANCELLED`.

Suggested delivery states: `QUEUED`, `CLAIMED`, `SENDING`, `ACCEPTED`, `DELIVERED`, `RETRY_SCHEDULED`, `FAILED_PERMANENTLY`, `DEAD_LETTERED`, `CANCELLED`, `EXPIRED`.

Provider acceptance is not proof that a recipient viewed or received a message. Preserve provider receipt semantics separately from inbox read state.

## Reliability

1. Persist notification intent and an outbox record in the same database transaction where possible.
2. Publish/consume using stable event IDs and idempotency keys.
3. Claim work with database-safe leases or equivalent concurrency control.
4. Persist each attempt and provider result.
5. Retry only transient failures with bounded exponential backoff and jitter.
6. Dead-letter exhausted or non-retryable work with a reason and correlation metadata.
7. Replay through an audited operation that retains the original logical notification identity.
8. Apply expiry and cancellation before dispatch and re-check them at the worker boundary.

Use at-least-once processing. External providers may accept a request even when the client times out; provider idempotency keys should be used where supported.

## Tenant and privacy boundaries

Tenant context comes from verified platform security context, not request payload trust. Every read, update, claim and delivery lookup must be tenant-scoped. Device tokens and provider credentials are secrets; encrypt them with platform-managed key material and redact them from logs. Push previews should default to minimal content for sensitive categories.

## Quarkus boundary

Quarkus is an adapter/runtime choice, not a domain dependency. The Quarkus REST adapter owns HTTP, CDI, validation and security integration. The JDBC composition module wires persistence implementations. Provider modules are independently selectable.

The shared Numou framework parent owns Quarkus BOM/plugin versions. The capability must not pin individual Quarkus extensions or override shared platform properties.
