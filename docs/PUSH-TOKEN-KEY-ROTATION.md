# Push-token ciphertext key rotation

## Current implementation boundary

Push tokens use AES-GCM ciphertext, a per-row key identifier, and authenticated data bound to tenant and recipient. `PushTokenKeyProvider` exposes the active encryption key and historical decryption-key lookup.

`LegacyPushTokenMigrator` migrates plaintext legacy rows into encrypted storage. It is **not** a ciphertext key-rotation worker. Changing the active key only affects new registrations and refreshes; existing ciphertext remains encrypted under its recorded key.

Until the dedicated worker described below is implemented and tested, retain every historical key referenced by stored rows. Never revoke an old key merely because the active key changed.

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

The future application use case should be framework-neutral and expose bounded batch execution. Suggested ports:

- `PushTokenKeyProvider`: resolve key handles by opaque key ID; prefer KMS operations or narrowly scoped key handles over exposing raw key bytes.
- `PushTokenRotationRepository`: fetch bounded candidate snapshots and conditionally replace a snapshot.
- `PushTokenCipher`: encrypt/decrypt the existing versioned envelope using the established AAD contract.
- `RotatePushTokenCiphertexts`: orchestrate a batch and return aggregate, non-sensitive outcomes.

### Bounded processing

- Require positive, validated limits for batch size, rows per invocation, concurrency, and retry count.
- Use deterministic keyset pagination; do not use OFFSET pagination.
- A batch size of at most 1,000 is a safe initial ceiling, subject to load testing and configuration validation.
- Do not hold database transactions open across remote KMS calls. Read a versioned candidate, perform cryptography, then conditionally update in a short transaction.
- A zero-row conditional update means the row changed or was deleted concurrently; count it as skipped and continue.
- A row already using the active key must not be rewritten.
- Dry-run may count eligible rows but must not decrypt, mutate, or expose token material.
- Restart recovery is query-based: remaining rows with non-active key IDs are the durable work queue.

### Failure behavior

| Failure | Required behavior |
|---|---|
| Missing/unknown historical key | Stop or quarantine with a safe reason; retain ciphertext |
| GCM authentication failure | Quarantine; never rewrite ciphertext |
| KMS timeout/throttling | Bounded retry with jitter |
| Concurrent token refresh | Conditional update loses; count skipped |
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
- Concurrent refresh is never overwritten.
- Concurrent workers cannot corrupt a row.
- Batch and per-run limits are enforced.
- Restart resumes remaining rows.
- Missing keys and authentication failures retain ciphertext and produce safe outcomes.
- Transient KMS failures retry within bounds.
- Dry-run performs no writes.
- PostgreSQL tests prove tenant isolation, conditional-update behavior, rollback, and concurrent execution.
- Operational restore drill verifies historical-key availability.

## Configuration contract

Validate the active key ID, maximum batch size, maximum rows per invocation, maximum concurrency, retry limit/backoff, dry-run flag, and host-owned trigger. Do not configure key bytes or embed KMS credentials in this capability.

## Release gate

Push delivery must remain unavailable to a deployment that cannot decrypt every registered token it may process. Key rotation is not complete until the worker, PostgreSQL integration tests, operational metrics, and backup/PITR recovery rehearsal are delivered. This runbook specifies the contract; it does not claim those capabilities already exist.
