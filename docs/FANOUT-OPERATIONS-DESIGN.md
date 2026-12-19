# Fan-out operator operations — security and recovery contract

## Status and scope

This document defines the next implementation milestone for operating durable notification fan-out requests. It is a contract, not a claim that operator endpoints or replay are already implemented.

The scope is deliberately limited to:
1. Tenant-scoped, read-only inspection of requests in DEAD state.
2. Explicitly authorized replay of a dead request.
3. An append-only audit record committed atomically with every replay state change.

It does not add a new queue, duplicate delivery-job storage, or a notification-content administration API.

## Existing behavior and the gap

The fan-out worker already claims due work with PostgreSQL FOR UPDATE SKIP LOCKED, uses expiring lease tokens, persists a deterministic provider-route snapshot before creating provider jobs, retries with bounded backoff, and moves exhausted or unrecoverable work to DEAD. The repository has no operator query, replay transition, operator identity contract, or replay audit store.

The current NotificationRequestContext is a recipient context. It must not be reused as an operator identity: an operator may act on behalf of a tenant without being the notification recipient.

## Authorization boundary

The host remains the authority for authentication, tenant membership, and authorization. Notification must not create a parallel role/group/permission model or parse JWT claims itself.

The application now defines distinct NotificationOperationsContext and NotificationOperationsAuthorizer ports. The host must implement them using verified identity and its canonical authorization capability; the Notification module does not infer tenant or actor from request data. The REST adapter may require authentication, but authentication alone is not sufficient.

Required permissions:
- notification.fanout.dead-letter.read — inspect dead-letter metadata.
- notification.fanout.dead-letter.replay — replay using the existing persisted route snapshot.

Tenant and actor identifiers are derived exclusively from the verified host context. They are never accepted from path/body/query fields. A request outside the operator's tenant scope must not reveal whether the request ID exists; return the same not-found behavior as an absent request.

Policy re-evaluation is intentionally excluded from this first replay capability. It requires a separate stronger permission and a delivery-job cancellation/supersession design because a dead fan-out request may already have materialized some provider jobs. Clearing its route snapshot could create additional sends under a changed policy and is unsafe without explicit reconciliation.

## Dead-letter inspection

The JDBC repository and application service implement the metadata-only tenant-scoped query and keyset cursor. Cursor payloads carry the tenant ID and are rejected when reused under a different verified tenant. The host REST layer still needs to serialize the cursor and map authorization/not-found exceptions consistently.

The read API returns metadata only:
- fan-out request ID and notification ID;
- status, attempt count, created time, and next-attempt time;
- safe failure code;
- route-resolved flag, policy version, and bounded provider codes.

It must not return notification title/body, recipient profile data, push tokens, ciphertext, credentials, raw provider exceptions, or internal lease tokens.

Queries are always tenant-scoped and filter to DEAD. Use keyset pagination ordered by created_at, id, with an opaque cursor bound to the tenant and filter. Page size is bounded (default 25, maximum 100). Do not use offset pagination for an unbounded operational queue.

## Replay command

The application service and JDBC repository implement explicit replay. PostgreSQL uses row locking, tenant-scoped state updates, database-side CURRENT_TIMESTAMP, and a unique tenant/operation key. The route snapshot columns are not modified by replay.

Replay is an explicit operator command, not an automatic retry and not a worker-side state transition.

The command contains:
- a client-generated operationId (UUID) used as an idempotency key;
- a required, trimmed reason (1–500 characters).

The implementation derives tenant and actor from the operations context, checks notification.fanout.dead-letter.replay, and accepts only a request currently in DEAD.

The replay transition is compare-and-set and must:
1. Lock or conditionally update the tenant-scoped dead request.
2. Set status to PENDING, clear lease fields, set next_attempt_at to the command's server-side current time, and reset attempt count to zero so the normal bounded retry budget applies afresh.
3. Preserve route_resolved, policy_version, and resolved_provider_codes exactly. The worker then reuses the snapshot and existing idempotent NotificationDeliveryEnqueuer.
4. Insert the replay audit row in the same database transaction.
5. Commit both changes together. If audit insertion fails, the state transition must roll back. If the conditional transition loses a race, no audit row is written.

A replay does not send provider traffic in the request thread. It only makes the durable request eligible for the existing worker.

The operationId is unique within a tenant. A repeated command with the same operation ID and identical target/action must return the original outcome without replaying again. Reusing that ID for a different target or action is an idempotency conflict. The reason and actor must not be overwritten on a duplicate.

## Append-only audit record

Migration V9 adds the replay audit table and request lookup index. The application exposes no audit update/delete operation; database grants and retention remain a host deployment responsibility.



The replay audit record should contain:
- audit ID, tenant ID, fan-out request ID;
- operation ID, actor principal ID, action (REPLAY_PRESERVE_ROUTE);
- bounded operator reason;
- previous status, previous attempt count, previous safe failure code;
- previous route-resolved flag and policy version (provider codes may be recorded as bounded non-secret metadata);
- server-side creation timestamp.

The audit table is append-only for the application role. Do not add update/delete methods to the application port. Do not store notification content, raw exceptions, tokens, credentials, or arbitrary request payloads. Database permissions and retention must be aligned with the host's audit/compliance policy.

## Persistence and concurrency invariants

- The replay transaction uses one JDBC connection for the row lock/CAS, state transition, and audit insert.
- Every SQL statement includes tenant_id; never fetch globally by request ID and check tenant in Java afterward.
- Only DEAD can transition through this command. A concurrent replay can succeed once.
- A failed audit insert rolls back the replay state.
- The route snapshot is immutable through replay.
- Existing delivery jobs remain authoritative for already materialized provider/device work; replay relies on their existing idempotency and must not duplicate their persistence.
- The worker remains the only component that materializes new delivery jobs.
- Operational endpoints must be disabled or fail closed until the host provides the operations context and authorization implementation.

## Required tests and acceptance criteria

### Application and authorization tests
- Missing operations context is unauthenticated.
- Authenticated principal without the read permission cannot inspect dead letters.
- Read permission cannot replay.
- Replay permission cannot bypass tenant scope.
- Reason validation and operation ID validation are enforced.
- A duplicate operation ID is idempotent for the same command and conflicts for another command.

### PostgreSQL integration tests
- Dead-letter listing is tenant-isolated and keyset-paginated with a stable order.
- Listing omits content, recipient details, lease token, and secret-bearing fields.
- Replay changes only a tenant-scoped DEAD request.
- Replay preserves route snapshot and policy version.
- Replay resets attempts and schedules immediately using server time.
- Two concurrent replay commands produce one transition and one audit row.
- Audit insertion failure rolls back the state transition.
- Replaying a non-dead request produces no state change or audit row.
- A replayed request is subsequently claimed by the existing worker and reuses the original provider route snapshot.

### Quarkus adapter tests
- Every endpoint requires authentication and the relevant host authorization permission.
- Tenant and actor are taken from the verified operations context, never client-supplied identifiers.
- Cross-tenant and absent IDs have indistinguishable not-found responses.
- Response DTOs contain metadata only.

## Deliberately deferred

- Re-resolving routes under changed policy.
- Cross-tenant/global support dashboards.
- Editing or deleting audit records.
- Direct provider delivery or delivery-job mutation from operator endpoints.
- Operator-managed provider credentials or device tokens.
- Automatic replay or bulk replay.

These require separate ownership, authorization, and reconciliation decisions.
