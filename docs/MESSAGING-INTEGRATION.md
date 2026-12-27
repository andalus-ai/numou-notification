# Messaging Integration Contract

## Purpose

Define the optional integration between Numou Notification and the separately owned Numou Messaging capability. This is an integration boundary, not a dependency that makes either capability mandatory for the other.

The canonical Messaging repository is https://github.com/andalus-ai/numou-messaging. At the time this contract was drafted, that repository had no implementation files; the contract is therefore a target boundary, not evidence of an existing Messaging API.

## Ownership

### Notification owns
- notification intent and durable inbox records;
- notification category, priority, expiry and user notification preferences;
- channel/provider routing and delivery orchestration;
- push/email/SMS/business-messaging/realtime notification delivery;
- notification delivery attempts, receipts and operational replay.

### Messaging owns
- direct and group conversations;
- conversation membership and lifecycle;
- message creation, editing/deletion policy and durable message history;
- message content, attachments and message-level metadata;
- message delivery/read receipts as conversation semantics;
- reactions, threading, presence and typing indicators where supported.

### Shared platform owns
- canonical identity and tenant context;
- authentication, authorization, consent/secret services where applicable;
- event transport, outbox/inbox reliability and observability primitives.

Neither capability may write to the other's persistence tables or reuse its internal entities.

## Optional dependency model

- Messaging must be useful when Notification is absent or disabled.
- Notification must be useful when Messaging is absent or disabled.
- Messaging publishes a versioned MessageCreated or MessageAvailable domain integration event through the canonical Numou event/reliability contracts.
- Notification consumes the event through an optional notification-adapter-messaging integration adapter.
- Notification does not become a synchronous dependency of message creation. Failure to send a push/email alert must not roll back a successfully persisted conversation message.
- A host may instead call a public Notification application port after committing a message, provided it preserves the same durable/outbox and idempotency semantics.

## Event contract direction

The Messaging-owned event should carry only the data required for notification orchestration:

- stable event ID and schema version;
- tenant reference and occurred-at timestamp from trusted platform context;
- message ID and conversation ID as opaque references;
- sender subject reference;
- recipient subject references or a secure recipient-resolution reference;
- message classification and safe preview policy metadata;
- correlation/causation identifiers and trace context.

Avoid copying the full message body, attachment bytes, credentials, provider tokens, or conversation history into Notification events. If a preview is required, use an explicitly classified, bounded, policy-approved preview or a secure reference resolved under authorization. Notification must not treat event fields as proof of current authorization.

The final event schema, recipient privacy model, and compatibility policy must be agreed with the Messaging owner before publishing a stable version. Do not invent a Messaging event API in Notification.

## Notification behavior

On receiving a valid event, Notification:
1. validates schema/version and tenant context using platform contracts;
2. deduplicates by stable event ID and idempotency scope;
3. checks notification preferences, consent, suppression and quiet-hour policy;
4. creates a notification inbox record with a deep link to the authorized conversation view;
5. evaluates channel/provider routes and persists an immutable route snapshot;
6. dispatches through configured channels;
7. records delivery outcomes independently from Messaging message state.

A recipient may have no eligible notification route. That is a successful policy result, not an event-processing failure.

The notification title/body should be generated from approved templates and safe metadata. The message itself remains canonical in Messaging. Opening the deep link must perform fresh authorization in the Messaging/API host.

## Receipt and state separation

- Messaging owns message-level delivery/read semantics within a conversation.
- Notification owns notification inbox read/archive/dismiss semantics.
- A push provider's delivered/read receipt is a transport observation, not a Messaging read receipt.
- Reading a Notification inbox item does not mark the conversation message read.
- Reading a conversation message may optionally trigger a separate Notification update/cleanup policy, but only through an explicit, versioned integration contract.

## Security and privacy

- Tenant and recipient identity must be validated against canonical platform context.
- Do not trust event-provided tenant or recipient fields without the event transport's authenticated producer and schema contract.
- Do not expose message body, attachment references or sender profile data to a provider unless channel policy and recipient authorization explicitly permit it.
- Notification logs and telemetry must exclude message content and personal endpoint data.
- Conversation links must not be bearer capabilities; the destination must authenticate and authorize the user.

## Compatibility and rollout

1. Establish Messaging ownership, domain model, public contracts and event reliability first.
2. Keep Notification's Messaging adapter optional and independently versioned.
3. Add consumer-driven contract tests with versioned event fixtures.
4. Test duplicate, delayed, out-of-order and replayed events.
5. Test Messaging operation with Notification disabled and Notification operation without Messaging installed.
6. Introduce any reverse integration only through a separate, explicitly reviewed contract; avoid cyclic Maven/runtime dependencies.
