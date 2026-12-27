# AGENTS.md — Numou Notification

## Mission
Build a reusable, provider-neutral notification capability for Numou products and standalone deployments. Notification owns notification intent, routing, persisted inbox state, preferences, templates, and delivery orchestration. It does not own business workflows, messaging conversations, identity, tenancy, or the platform event bus.

## Architecture rules
- Preserve dependency direction: domain -> application -> ports/SPI; adapters depend inward.
- Keep domain/application free of Quarkus, Jakarta, provider SDK, database, and transport dependencies. Maintain Maven Enforcer architecture guards.
- Keep provider-specific behavior behind optional provider SPIs.
- Reuse Numou Foundation, Identity, Tenant, Event, Reliability, and Security contracts. Do not create competing identifiers, tenant context, event buses, or shared primitives.
- Keep the persisted inbox as the user-visible source of truth. Delivery channels are not canonical notification records.
- Enforce tenant scope in every repository query and authorization decision.
- Design for at-least-once processing; never claim exactly-once delivery.
- Keep provider credentials and device tokens out of logs; encrypt secrets/tokens at rest with host-managed keys.

## Quarkus 4 and Java baseline
- Target Numou Core Quarkus 4.0.2 and Java 21.
- Inherit tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT, not the Core reactor aggregator.
- Audit Quarkus 4 compatibility before changing APIs. Do not mix javax.* and jakarta.*.
- Never claim build/test success unless executed and observed.

## Reliability and fan-out invariants
- Inbox creation appends notification.created through Numou Reliability's JdbcOutboxAppendPort on the exact same JDBC connection and transaction.
- The durable fan-out request is inserted in that same transaction, only when the inbox insert wins. It is an internal delivery-workflow record, not a second platform outbox.
- Host supplies the canonical appender bean, event registry entry, shared platform_outbox migration, route resolver, configured provider-code set, and scheduler invocation.
- Do not guess a default provider or select one based on adapter registration order.
- The application route resolver receives only tenant/recipient/notification identifiers and notification type; it does not receive notification body/title, tokens, or credentials.
- Route results carry a bounded policy version and at most 16 unique provider routes, ordered by priority then provider code. An explicit empty result means policy successfully selected no routes; resolver failure must be thrown and retried.
- Persist the exact route snapshot and policy version under the current lease before creating any provider jobs. Retries must reuse that snapshot and must not silently re-resolve changed policy after partial progress.
- Route snapshots are immutable during normal retry. Any future policy re-evaluation/replay must be an explicit, audited operation.
- Fan-out delegates per-device job creation to the existing NotificationDeliveryEnqueuer; it must not duplicate delivery-job persistence or send provider traffic.
- Fan-out requests use bounded FOR UPDATE SKIP LOCKED claims, expiring leases, fresh fencing tokens, tenant-scoped transitions, bounded retries, and safe failure codes.
- Partial job creation is safe because delivery-job enqueue is idempotent by tenant, notification, device, and provider.
- Never log notification content, device tokens, ciphertext, credentials, or raw provider exceptions.

## Operator operations and audit
- The current NotificationRequestContext is recipient-scoped and MUST NOT be reused as an operator identity.
- Derive operator tenant/principal only from a host-provided verified operations context; never accept them from request DTOs, paths, query parameters, or unverified headers.
- Delegate permission decisions to the host's canonical authorization capability. Do not introduce a Notification-local role/group/permission store.
- Keep dead-letter read and replay permissions separate. Require notification.fanout.dead-letter.read and notification.fanout.dead-letter.replay respectively.
- Dead-letter inspection is tenant-scoped, keyset-paginated, and metadata-only. Never expose notification content, recipient profile data, tokens, ciphertext, credentials, raw provider exceptions, or lease tokens.
- Replay is an explicit, idempotent operator command with a bounded reason and operation ID. It may transition only DEAD to PENDING.
- Replay must preserve the exact persisted route snapshot. Do not clear or re-resolve routes during ordinary replay; partial delivery may already exist.
- Persist the replay audit row and DEAD-to-PENDING transition in the same JDBC transaction. Audit failure must roll back the state transition.
- Audit records are append-only, tenant-scoped, and contain actor, action, reason, safe prior state, and server timestamp—not notification content or secrets.
- Do not expose operator endpoints until the host supplies verified operations context and authorization implementations.

## Push-token cryptography
- Use AES-GCM with fresh 96-bit nonce and 128-bit authentication tag.
- Bind ciphertext to tenant and recipient using versioned AAD.
- Production keys belong in host KMS/secret manager; never store key bytes in source, database, logs, or exceptions.
- Active-key switch alone is not key rotation; require bounded ciphertext re-encryption and backup/PITR retirement gates.
- Existing LegacyPushTokenMigrator handles plaintext legacy rows only, not ciphertext rotation.
- JdbcPushTokenCiphertextRotator handles bounded ciphertext re-encryption in PostgreSQL batches; it must preserve owner-bound AAD, use SKIP LOCKED and conditional updates, and never retire historical keys without backup/PITR gates.
- The initial JDBC rotator performs cryptography inside its bounded transaction because the current key-provider SPI returns local SecretKey handles; revisit this boundary before introducing remote KMS calls.

## Tests and quality gates
- Domain/application tests cover state transitions, idempotency, retry classification, and routing.
- PostgreSQL Testcontainers cover tenant isolation, concurrent claims, fencing, rollback, restart recovery, route-snapshot recovery, partial fan-out progress, and key rotation.
- Operator tests must cover permission separation, tenant isolation, replay idempotency, route-snapshot preservation, and atomic audit rollback.
- Docker-capable CI is required for integration suites.
- Test Quarkus 4 startup and REST endpoints on Java 21.
- Keep one cohesive PR per milestone.

## Documentation
Update README and relevant capability docs when contracts, migrations, configuration, or operations change. Keep detailed guidance under docs/.

## Operator operations security
- Operator identity must come only from Numou Security's verified `CurrentSecurity` context after token validation and tenant resolution.
- Keep Notification application authorization asynchronous using JDK `CompletionStage`; never block on Mutiny or call `await().indefinitely()` from request execution.
- Map dead-letter inspection to `READ` on `NotificationFanoutDeadLetter` and replay to `PERFORM` on `NotificationFanoutReplay`; do not collapse replay into generic update permission.
- Verify tenant and principal arguments against the active verified request context before asking Security to authorize.
- Fail closed on missing context, mismatched identity, unknown permission, or authorization infrastructure failure.
- Keep Notification operator roles opt-in. Hosts must explicitly merge `NotificationOperatorRolePermissions.defaults()` and assign roles through their identity administration workflow.
- Do not expose operator HTTP endpoints until the host's authentication, tenant-resolution, role-assignment, and error-mapping integration is verified.
- See `docs/NOTIFICATION-SECURITY-OPERATIONS.md` for the permission mapping and host integration contract.
