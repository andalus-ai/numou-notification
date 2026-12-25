package tech.kayys.numou.notification.persistence.jdbc;

import tech.kayys.numou.notification.application.port.PushTokenProtector;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Bounded, restart-safe re-encryption of already encrypted push-device tokens.
 *
 * <p>This is deliberately separate from {@link JdbcLegacyPushTokenMigrator}:
 * legacy migration encrypts plaintext rows, while this worker changes the key
 * protecting ciphertext rows. Each invocation processes one bounded batch.
 * PostgreSQL row locks prevent concurrent rotators from selecting the same
 * candidate, and conditional updates protect against stale writes.</p>
 */
public final class JdbcPushTokenCiphertextRotator {
    private static final int MAX_BATCH_SIZE = 1_000;

    private final DataSource dataSource;
    private final PushTokenProtector tokenProtector;
    private final PushTokenKeyProvider keyProvider;

    public JdbcPushTokenCiphertextRotator(
            DataSource dataSource,
            PushTokenProtector tokenProtector,
            PushTokenKeyProvider keyProvider) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource is required");
        this.tokenProtector = Objects.requireNonNull(tokenProtector, "tokenProtector is required");
        this.keyProvider = Objects.requireNonNull(keyProvider, "keyProvider is required");
    }

    /**
     * Processes at most {@code batchSize} encrypted rows. Re-running this
     * method is safe: rows already protected by the active key are not selected.
     * Dry-run only counts eligible rows and performs no decryption or writes.
     */
    public BatchResult rotateBatch(int batchSize, boolean dryRun) {
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("batchSize must be between 1 and " + MAX_BATCH_SIZE);
        }

        PushTokenKeyProvider.KeyMaterial active = Objects.requireNonNull(
                keyProvider.activeKey(), "active push-token key is required");
        String activeKeyId = active.keyId();

        if (dryRun) {
            return new BatchResult(0, 0, countEligible(activeKeyId), true);
        }

        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                int rotated = rotateLockedBatch(connection, batchSize, activeKeyId);
                long remaining = countEligible(connection, activeKeyId);
                connection.commit();
                return new BatchResult(rotated, rotated, remaining, false);
            } catch (Exception failure) {
                try {
                    connection.rollback();
                } catch (SQLException ignored) {
                    // Preserve the safe, non-sensitive failure below.
                }
                throw new IllegalStateException(
                        "Push-token ciphertext rotation batch failed; no rows were committed");
            } finally {
                try {
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Connection is closed immediately after this method.
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to execute push-token ciphertext rotation batch");
        }
    }

    private int rotateLockedBatch(Connection connection, int batchSize, String activeKeyId)
            throws SQLException {
        String selectSql = """
                SELECT id, tenant_id, recipient_id, provider_token_key_id,
                       provider_token_ciphertext
                FROM notification_push_device
                WHERE provider_token IS NULL
                  AND provider_token_ciphertext IS NOT NULL
                  AND provider_token_key_id IS NOT NULL
                  AND provider_token_key_id <> ?
                ORDER BY created_at, id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """;
        String updateSql = """
                UPDATE notification_push_device
                SET provider_token_ciphertext = ?,
                    provider_token_key_id = ?
                WHERE id = ?
                  AND tenant_id = ?
                  AND recipient_id = ?
                  AND provider_token IS NULL
                  AND provider_token_key_id = ?
                  AND provider_token_ciphertext = ?
                """;

        int rotated = 0;
        try (PreparedStatement select = connection.prepareStatement(selectSql)) {
            select.setString(1, activeKeyId);
            select.setInt(2, batchSize);
            try (ResultSet rows = select.executeQuery();
                 PreparedStatement update = connection.prepareStatement(updateSql)) {
                while (rows.next()) {
                    var tenantId = rows.getObject("tenant_id", java.util.UUID.class);
                    var recipientId = rows.getObject("recipient_id", java.util.UUID.class);
                    String oldKeyId = rows.getString("provider_token_key_id");
                    String oldCiphertext = rows.getString("provider_token_ciphertext");

                    String plaintext = tokenProtector.reveal(
                            tenantId, recipientId, oldKeyId, oldCiphertext);
                    PushTokenProtector.EncryptedToken replacement =
                            tokenProtector.protect(tenantId, recipientId, plaintext);

                    update.setString(1, replacement.ciphertext());
                    update.setString(2, replacement.keyId());
                    update.setObject(3, rows.getObject("id", java.util.UUID.class));
                    update.setObject(4, tenantId);
                    update.setObject(5, recipientId);
                    update.setString(6, oldKeyId);
                    update.setString(7, oldCiphertext);
                    if (update.executeUpdate() != 1) {
                        throw new IllegalStateException("Push-token row changed during ciphertext rotation");
                    }
                    rotated++;
                }
            }
        }
        return rotated;
    }

    private long countEligible(String activeKeyId) {
        try (Connection connection = dataSource.getConnection()) {
            return countEligible(connection, activeKeyId);
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to count push-token ciphertext rotation candidates");
        }
    }

    private long countEligible(Connection connection, String activeKeyId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COUNT(*)
                FROM notification_push_device
                WHERE provider_token IS NULL
                  AND provider_token_ciphertext IS NOT NULL
                  AND provider_token_key_id IS NOT NULL
                  AND provider_token_key_id <> ?
                """)) {
            statement.setString(1, activeKeyId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Unable to count rotation candidates");
                return rows.getLong(1);
            }
        }
    }

    public record BatchResult(
            int scannedRows,
            int rotatedRows,
            long eligibleRowsRemaining,
            boolean dryRun) {
        public BatchResult {
            if (scannedRows < 0 || rotatedRows < 0 || eligibleRowsRemaining < 0) {
                throw new IllegalArgumentException("rotation counts cannot be negative");
            }
            if (rotatedRows > scannedRows) {
                throw new IllegalArgumentException("rotatedRows cannot exceed scannedRows");
            }
        }

        public boolean complete() {
            return eligibleRowsRemaining == 0;
        }
    }
}
