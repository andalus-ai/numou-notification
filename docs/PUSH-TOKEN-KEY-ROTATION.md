# Push-token key rotation runbook

## Current implementation boundary

Push tokens are stored as AES-GCM ciphertext with a per-row key identifier. The authenticated data binds ciphertext to the tenant and recipient. `PushTokenKeyProvider` exposes an active encryption key and lookup of historical decryption keys.

The existing `LegacyPushTokenMigrator` migrates **plaintext legacy rows** into encrypted storage in bounded, audited transactions. It is not a ciphertext key-rotation tool. Changing the active key affects new registrations; it does not re-encrypt rows already protected by an older key.

Until a dedicated ciphertext-rotation worker is implemented and verified, retain every key referenced by stored rows. Do not revoke or delete an old key merely because the active key has changed.

## Required rotation sequence

1. Create a new key in the host KMS/secret manager. Use a unique, immutable key ID; never reuse an ID for different key material.
2. Deploy key lookup support for both the new key and every currently referenced historical key to all delivery workers and application instances.
3. Verify decrypt access for historical keys from every deployment region/environment. Do not make the new key active until this succeeds.
4. Switch `activeKey()` to the new key. New registrations and token refreshes are now encrypted with it.
5. Keep old keys decrypt-only while a future bounded ciphertext-rotation worker re-encrypts rows. The worker must decrypt using the row's stored key ID, encrypt with the active key, and update the ciphertext and key ID in one database transaction.
6. Verify the old-key row count is zero across the primary database and all relevant replicas. Include disabled devices and any retained rows; do not count only active registrations.
7. Retain old keys for the agreed backup/PITR retention window and recovery policy. Only then may the key owner schedule revocation.

## Requirements for the future rotation worker

- Use bounded batches (maximum 1,000 rows), deterministic ordering, and `FOR UPDATE SKIP LOCKED` for multiple workers.
- Select encrypted rows whose `provider_token_key_id` differs from the active key ID. Never select or log plaintext token values outside the protected worker process.
- Use tenant and recipient IDs as AES-GCM AAD exactly as the existing protector does.
- Update with compare-and-set predicates including row ID and the previously observed key ID, preventing stale workers from overwriting a concurrent token refresh.
- Keep decrypt, encrypt, and update within one transaction per batch. Roll back the whole batch on any failure.
- Preserve `token_fingerprint`, device ownership, timestamps, and device lifecycle state; rotation is not a re-registration.
- Write count-only audit records with batch ID, start/completion time, old/new key IDs, scanned/rotated/remaining counts, outcome, and a bounded failure code. Never persist tokens, ciphertext, key bytes, or exception messages.
- Make reruns safe. A row already on the active key must not be rewritten.
- Emit metrics for batch duration, rows rotated, remaining rows by key ID, and failures. Avoid tenant IDs and token values as metric labels.
- Provide a dry-run count and an explicit operator authorization gate before writes.

## Operational safeguards

- A missing historical key is a hard failure. Do not silently skip the row or mark it rotated.
- A KMS outage must stop the batch and preserve the previous ciphertext.
- Do not use a single global static key, environment variable copied into logs, database-stored key material, or source-controlled secrets.
- Keep key IDs non-secret but treat their inventory as operationally sensitive.
- Test wrong-tenant/wrong-recipient AAD, tampered ciphertext, missing historical keys, concurrent refresh during rotation, rollback, worker restart, and multiple workers.
- Rehearse restoration from backup with the complete historical key set before retiring a key.

## Current release gate

Push delivery must remain disabled for any deployment that cannot decrypt all registered tokens it may process. Key rotation is **not complete** until the future worker, PostgreSQL integration tests, operational metrics, and recovery rehearsal are delivered. This document describes the safe sequence; it does not claim those capabilities already exist.
