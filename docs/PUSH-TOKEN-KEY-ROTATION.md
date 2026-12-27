# Push-token ciphertext key rotation

## Current implementation boundary

Push tokens use AES-GCM ciphertext, a per-row key identifier, and authenticated data bound to tenant and recipient. `PushTokenKeyProvider` exposes the active encryption key and historical decryption-key lookup.

`LegacyPushTokenMigrator` migrates plaintext legacy rows into encrypted storage. It is **not** a ciphertext key-rotation worker. Changing the active key only affects new registrations and refreshes; existing ciphertext remains encrypted under its recorded key.

`JdbcPushTokenCiphertextRotator` now provides a first bounded JDBC implementation. It processes one batch per invocation, uses PostgreSQL `FOR UPDATE SKIP LOCKED`, conditionally updates against the observed owner/key/ciphertext, and resumes by selecting rows still using a non-active key. Its current implementation performs cryptography while holding the batch transaction because the existing `PushTokenKeyProvider` exposes local `SecretKey` material; this must be revisited before adopting a remote KMS API. It fails closed and rolls back the batch on missing keys or authentication errors. Persistent quarantine, operator audit, scheduler wiring, multi-worker verification, and backup/PITR retirement evidence are not implemented yet. Retain every historical key referenced by stored rows.

## Rotation invariants

- Use AES-GCM with a fresh 96-bit nonce and 128-bit authentication tag for every encryption.
- Keep key bytes exclusively in the host KMS/secret manager. The database stores only the opaque key ID and encrypted envelope.
- Treat key IDs as immutable identifiers; never reuse an ID for different key material.
- Preserve the existing versioned AAD contract exactly: tenant ID and recipient ID must remain authenticated. Include envelope version and record purpose if already part of the established contract; do not silently change AAD compatibility.
- Decryption requires a verified owner context. A wrong tenant or recipient must fail authentication.
- Never log tokens, plaintext, ciphertext, nonce/tag, key bytes, raw KMS responses, or raw cryptographic exceptions.

## Required rotation sequence

1. Provision a new key in the host KMS and make it available for encryption and decryption.
2. Verify every running instance can still resolve all historical keys needed by its rows.
3. Switch the active key ID. New registrations and token refreshes use the new key.
4. Run a dedicated bounded ciphertext-rotation worker. For each row, decrypt using its recorded key ID and owner-bound AAD, then encrypt using the active key and a fresh nonce.
5. Conditionally update the envelope and key ID. Include row ID, observed key ID, and a row version or ciphertext fingerprint in the update predicate so a concurrent token refresh cannot be overwritten.
6. Repeat bounded scans until no eligible rows remain. Run an independent verification scan.
7. Keep historical keys available for the full backup/PITR retention window and complete a restore rehearsal before retirement.

## Worker contract

The current implementation lives in the JDBC adapter as `JdbcPushTokenCiphertextRotator`. It is an adapter-level maintenance primitive, not yet a framework-neutral application use case. The intended future application boundary remains:

- `PushTokenKeyProvider`: resolve key handles by opaque key ID; prefer KMS operations or narrowly scoped key handles over exposing raw key bytes.
- `PushTokenRotationRepository`: fetch bounded candidate snapshots and conditionally replace a snapshot.
- `PushTokenCipher`: encrypt/decrypt the existing versioned envelope using the established AAD contract.
- `RotatePushTokenCiphertexts`: orchestrate a batch and return aggregate, non-sensitive outcomes.

### Bounded processing

- Require positive, validated limits for batch size, rows per invocation, concurrency, and retry count.
- The current implementation processes one bounded batch per invocation (maximum 1,000 rows) and orders candidates by `created_at, id`. Remaining non-active-key rows form the restart cursor; keyset pagination can be introduced if a future worker needs a multi-page invocation.
- PostgreSQL `FOR UPDATE SKIP LOCKED` lets concurrent workers claim disjoint rows.
- The current provider returns local `SecretKey` handles, so cryptography occurs inside the batch transaction. If the provider changes to remote KMS operations, move remote calls outside long-lived transactions and use compare-and-set updates.
- Conditional updates include row ID, tenant, recipient, observed key ID, and observed ciphertext. A mismatch fails and rolls back the batch.
- A row already using the active key must not be rewritten.
- Dry-run may count eligible rows but must not decrypt, mutate, or expose token material.
- Restart recovery is query-based: remaining rows with non-active key IDs are the durable work queue.

### Failure behavior

| Failure | Required behavior |
|---|---|
| Missing/unknown historical key | Current implementation rolls back the whole batch with a safe error; persistent quarantine is pending |
| GCM authentication failure | Current implementation rolls back the whole batch; persistent quarantine is pending |
| KMS timeout/throttling | Bounded retry with jitter |
| Concurrent token refresh | Row lock plus conditional update prevents stale overwrite; mismatch rolls back batch |
| Device deleted during processing | Conditional update affects zero rows; count skipped |
| Invalid envelope/version | Quarantine with safe reason code |
| Worker restart | Resume from rows still using non-active keys |

Quarantine metadata may contain a record reference, tenant scope, key ID, safe reason code and timestamps. It must not contain token material or exception text.

## Audit and observability

Record count-only batch metadata: batch ID, actor or scheduler identity, start/completion time, old/new key IDs, scanned/rotated/skipped/remaining counts, outcome, and bounded failure code. Audit records must not contain tokens, ciphertext, credentials, or exception messages.

Expose aggregate batch duration, rows rotated, remaining rows by key ID, and failures. Do not use tenant IDs, recipient IDs, device IDs, or token values as metric labels.

The host owns scheduling, KMS credentials, operator authorization, and the maintenance execution context. Notification owns rotation invariants and persistence behavior.

## Key retirement gates

An old key may be retired only after:

- Two independent scans report zero live rows encrypted with that key, including disabled-device rows and all relevant tenant partitions.
- Replicas and delayed jobs cannot reintroduce ciphertext using the old key.
- Backup and PITR retention no longer includes ciphertext requiring the old key, or the key remains decrypt-capable for that entire retention period.
- A restore rehearsal confirms retained backups can be decrypted.
- Rollback artifacts and all running deployments no longer require the old key.
- Security operations records approval, key ID, verification evidence, backup/PITR boundary, and approval timestamp.

A zero count in the primary live table alone is not sufficient.

## Required tests

- Round-trip encryption/decryption for every supported envelope version.
- Wrong tenant/recipient and tampered ciphertext fail authentication.
- Fresh nonce per encryption.
- Rotation changes key ID and ciphertext but preserves ownership, fingerprint, and lifecycle fields.
- Concurrent refresh is never overwritten (integration test pending).
- Concurrent workers cannot corrupt a row (integration test pending).
- Batch size is capped at 1,000 and one invocation handles one batch.
- Restart resumes remaining rows through subsequent invocations.
- Missing keys and authentication failures roll back the batch and retain ciphertext; persistent quarantine tests remain pending.
- Transient KMS failures retry within bounds.
- Dry-run performs no writes.
- PostgreSQL tests prove tenant isolation, conditional-update behavior, rollback, and concurrent execution.
- Operational restore drill verifies historical-key availability.

## Configuration contract

Validate the active key ID, maximum batch size, maximum rows per invocation, maximum concurrency, retry limit/backoff, dry-run flag, and host-owned trigger. Do not configure key bytes or embed KMS credentials in this capability.

## Release gate

Push delivery must remain unavailable to a deployment that cannot decrypt every registered token it may process. Key rotation is not complete until the worker, PostgreSQL integration tests, operational metrics, and backup/PITR recovery rehearsal are delivered. This runbook specifies the contract; it does not claim those capabilities already exist.
