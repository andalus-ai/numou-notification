# Channel and Provider Architecture

## Status

Target contract for the multi-channel delivery foundation. This document defines boundaries and semantics; it does not claim that every channel adapter is implemented.

## 1. Vocabulary and ownership

- **Notification** is the durable user-facing intent and inbox record.
- **Channel** is a delivery modality with its own content and lifecycle semantics (for example, email, push, SMS, in-app, realtime, or voice).
- **Provider** is an implementation/vendor or host integration that delivers through a channel (for example, SMTP, an email API, FCM, APNs, or a regional SMS gateway).
- **Route** is a policy-selected provider/channel destination for one notification delivery.
- **Delivery** is one logical attempt stream for a notification through a selected route and recipient endpoint.
- **Attempt** is one concrete invocation of a provider adapter.
- **Receipt** is an authenticated provider observation, such as accepted, delivered, bounced, rejected, or read where that provider actually supports the signal.

A channel is not a provider, and a provider is not a business capability. Multiple providers may implement one channel. One provider may expose multiple channel capabilities, but it must declare each independently.

## 2. Notification ownership and non-ownership

Notification owns:
- notification intent and persistent inbox state;
- channel-neutral routing policy evaluation and immutable route snapshots;
- delivery work, attempts, retry scheduling, expiry and dead-letter lifecycle;
- channel/provider capability discovery and provider selection;
- user/tenant notification preferences, schedules and delivery consent references;
- normalization of provider outcomes into Notification delivery observations;
- operational metadata, audit and delivery observability.

Notification does not own:
- person, organization, tenant, principal, credential, authorization or secret lifecycle;
- the platform event bus or generic broker;
- conversations, chat threads, message history, participant membership, presence or message attachments;
- campaign audience management, marketing automation or business workflow decisions;
- provider credentials/key material (host Security/Secrets/KMS capabilities own those).

## 3. Layering and dependency direction

Business capabilities express notification intent through a public application contract or versioned event. Notification evaluates policy, persists the inbox record and durable delivery work, then dispatches through provider ports.

Domain and application modules remain framework-, database-, broker-, serialization- and vendor-SDK-neutral. Provider adapters depend inward on the provider SPI. Composition modules wire selected adapters; registering an adapter does not implicitly enable or select it.

No business capability may depend on a concrete provider adapter or provider SDK.

## 4. Provider SPI contract

The provider SPI should be small and capability-oriented. Its conceptual responsibilities are:

- stable provider code and channel identity;
- declared protocol/API contract version;
- declared supported capabilities and limitations;
- request validation before dispatch;
- idempotent dispatch using a Notification-generated delivery/idempotency key where supported;
- normalized submission outcome with provider reference and retry classification;
- optional authenticated receipt parsing/verification;
- bounded health/readiness information that does not expose credentials or recipient data.

The SPI must not expose framework types (Quarkus, CDI, Mutiny), persistence entities, HTTP request/response objects, provider SDK classes, or raw secrets to domain/application contracts. Adapters may use these internally.

A provider descriptor must declare:
- provider code (stable, unique within the host composition);
- supported channel(s);
- supported payload/content capabilities;
- maximum payload and attachment constraints where known;
- supported receipt types;
- idempotency support and key scope;
- rate-limit model if known;
- region/data-residency constraints if applicable;
- configuration schema/version identifier, not configuration values or credentials.

Capability declarations are descriptive contracts, not guarantees that the provider is currently healthy or enabled.

## 5. Channel capability model

Do not force all channels into a single lowest-common-denominator payload. Keep a shared envelope for correlation, tenant/recipient references, locale, expiry, priority, idempotency, and safe metadata, with channel-specific payloads behind typed contracts.

Examples of channel-specific capabilities:
- In-app: durable inbox item, action references, grouping, read/archive/dismiss semantics.
- Push: platform-specific presentation constraints, device endpoints, collapse keys, TTL, minimal preview and deep link.
- Email: subject, text/HTML alternatives, sender identity, attachments where permitted, unsubscribe/compliance headers.
- SMS: segment/encoding limits, sender identity, destination restrictions and delivery receipts.
- Business messaging: provider-approved templates, interactive components, opt-in/session constraints and provider-specific policy.
- Realtime: connection/session delivery hints; it is an acceleration signal, never the canonical inbox record.
- Voice: locale, synthesized content or approved media reference, call status and consent/legal constraints.

The shared envelope must not contain provider credentials, device tokens, raw message content in routing keys, or unbounded arbitrary attributes.

## 6. Routing and provider selection

Routing is policy-driven and deterministic for a given policy version and input. Inputs may include tenant, recipient reference, notification type/category, priority, locale, region, consent/preferences, endpoint availability, and provider health/capability. Routing must not require the notification body or secrets.

Rules:
- No implicit provider default and no adapter-registration-order selection.
- A host may configure multiple providers for one channel with explicit priority, eligibility and failover rules.
- Route selection is persisted as an immutable, versioned snapshot before provider jobs are created.
- Retries reuse the persisted snapshot; configuration changes do not silently reroute partially delivered notifications.
- Explicit policy re-evaluation is a separate audited operation with reconciliation semantics.
- Fallback is policy-controlled and must not turn a provider timeout into an unsafe duplicate send on another channel without a defined idempotency/reconciliation rule.
- Tenant/provider configuration and quotas are resolved through host-owned configuration and secret contracts.

## 7. Delivery and receipt semantics

At-least-once processing is the platform guarantee. Exactly-once external delivery is not claimed.

Keep these observations distinct:
- **submitted/accepted:** provider accepted the request for processing;
- **delivered:** provider reports delivery to its defined destination/device;
- **read/viewed:** provider reports a read/view signal, only where supported;
- **failed:** provider reports a terminal failure;
- **unknown:** outcome cannot be established, such as a timeout after request transmission.

Do not infer delivered from accepted, or read from delivered. Do not infer inbox read state from a channel receipt. Preserve provider-native receipt type/time/reference as bounded metadata alongside the normalized observation.

A provider timeout after transmission is an ambiguous outcome. Retry behavior must account for provider idempotency support and the channel's duplicate-send risk. Delivery IDs and attempt IDs are stable across retries at their respective scopes.

## 8. Webhooks and inbound provider callbacks

Provider callbacks are untrusted until verified. Adapters must:
- verify signatures/authentication using host-managed secret/key material;
- enforce timestamp/replay windows and provider event deduplication;
- bind callback references to a known tenant-scoped delivery without trusting tenant IDs supplied by the callback;
- validate provider event type and schema/version;
- persist the receipt idempotently before acknowledging where required;
- redact payloads and credentials from logs;
- quarantine malformed, unverifiable or uncorrelatable callbacks for safe operations review.

Do not expose a generic unauthenticated webhook endpoint that accepts arbitrary delivery-state transitions.

## 9. Security, privacy and compliance

- Resolve tenant, recipient and actor context from verified platform contracts, never caller-supplied tenant claims alone.
- Provider credentials and cryptographic keys remain host-managed; Notification stores references, not raw secrets.
- Device tokens and sensitive endpoint data are encrypted at rest and access-controlled.
- Logs, traces and metrics must not contain message bodies, email addresses, phone numbers, push tokens, credentials or arbitrary high-cardinality identifiers.
- Apply data minimization, retention, consent, suppression and regional policy before routing.
- Treat channel-specific legal and provider policy constraints as explicit eligibility rules.
- Do not use a marketing opt-out or generic preference to suppress legally required/security-critical communications without an approved policy.

## 10. Initial channel rollout

1. In-app inbox (canonical record; not an external provider).
2. Push (FCM/APNs/Web Push as separately declared adapters).
3. Email (SMTP and API providers behind the same channel contract, with declared feature differences).
4. SMS and business messaging as optional adapters.
5. Realtime (WebSocket/SSE) as inbox invalidation/acceleration, not a replacement for durable storage.
6. Voice and other specialized channels only when a concrete host use case justifies them.

Provider integrations are optional modules. The core must remain useful with no external provider configured.

## 11. Conformance requirements

Every provider adapter must pass deterministic contract tests covering:
- descriptor identity, channel and capability declaration;
- request validation and unsupported-capability rejection;
- stable idempotency key propagation;
- accepted, retryable, permanent, throttled and ambiguous outcomes;
- timeout and exception redaction;
- receipt signature verification and replay/deduplication where applicable;
- tenant-safe correlation and unknown-reference handling;
- payload limits and channel-specific semantics.

Live provider credentials are not required in CI. Use deterministic fakes and provider sandbox tests only as optional, separately gated suites.
