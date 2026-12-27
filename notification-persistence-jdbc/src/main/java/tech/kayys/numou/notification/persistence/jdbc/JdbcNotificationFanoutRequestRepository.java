package tech.kayys.numou.notification.persistence.jdbc;

import tech.kayys.numou.notification.application.port.NotificationFanoutRequestRepository;
import tech.kayys.numou.notification.domain.NotificationFanoutRequest;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL fan-out work queue with bounded SKIP LOCKED claims and lease fencing. */
public final class JdbcNotificationFanoutRequestRepository implements NotificationFanoutRequestRepository {
    private static final String COLUMNS = "id, tenant_id, recipient_id, notification_id, status, attempt_count, "
            + "created_at, next_attempt_at, lease_token, lease_until, policy_version, route_resolved, "
            + "resolved_provider_codes, last_failure_code";
    private final DataSource dataSource;

    public JdbcNotificationFanoutRequestRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource is required");
    }

    @Override
    public List<NotificationFanoutRequest> claimDue(Instant now, Instant leaseExpiry, int limit, UUID leaseToken) {
        Objects.requireNonNull(now, "now is required");
        Objects.requireNonNull(leaseExpiry, "leaseExpiry is required");
        Objects.requireNonNull(leaseToken, "leaseToken is required");
        if (!leaseExpiry.isAfter(now)) throw new IllegalArgumentException("leaseExpiry must be after now");
        if (limit < 1 || limit > NotificationFanoutRequest.MAX_CLAIM_BATCH)
            throw new IllegalArgumentException("limit must be between 1 and " + NotificationFanoutRequest.MAX_CLAIM_BATCH);
        String sql = "WITH candidates AS (SELECT id FROM notification_fanout_request "
                + "WHERE ((status IN ('PENDING', 'RETRY_WAIT') AND next_attempt_at <= ?) "
                + "OR (status = 'IN_FLIGHT' AND lease_until <= ?)) "
                + "ORDER BY next_attempt_at, created_at, id FOR UPDATE SKIP LOCKED LIMIT ?) "
                + "UPDATE notification_fanout_request request SET status = 'IN_FLIGHT', "
                + "attempt_count = request.attempt_count + 1, lease_token = ?, lease_until = ? "
                + "FROM candidates WHERE request.id = candidates.id "
                + "RETURNING request.id, request.tenant_id, request.recipient_id, request.notification_id, "
                + "request.status, request.attempt_count, request.created_at, request.next_attempt_at, "
                + "request.lease_token, request.lease_until, request.policy_version, request.route_resolved, "
                + "request.resolved_provider_codes, request.last_failure_code";
        try (Connection connection = dataSource.getConnection()) {
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setTimestamp(1, Timestamp.from(now));
                statement.setTimestamp(2, Timestamp.from(now));
                statement.setInt(3, limit);
                statement.setObject(4, leaseToken);
                statement.setTimestamp(5, Timestamp.from(leaseExpiry));
                List<NotificationFanoutRequest> result = new ArrayList<>();
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) result.add(map(rows));
                }
                connection.commit();
                return List.copyOf(result);
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(auto);
            }
        } catch (SQLException e) {
            throw failure("claim fan-out requests", e);
        }
    }

    @Override
    public Optional<NotificationFanoutRequest> markResolved(
            UUID tenantId, UUID requestId, UUID leaseToken, String policyVersion, List<String> providerCodes) {
        String version = bounded(policyVersion, NotificationFanoutRequest.MAX_POLICY_VERSION_LENGTH, "policyVersion");
        Objects.requireNonNull(providerCodes, "providerCodes is required");
        if (providerCodes.size() > NotificationFanoutRequest.MAX_ROUTES)
            throw new IllegalArgumentException("too many provider routes");
        List<String> normalized = providerCodes.stream()
                .map(code -> bounded(code, NotificationFanoutRequest.MAX_PROVIDER_CODE_LENGTH, "providerCode"))
                .toList();
        if (new java.util.HashSet<>(normalized).size() != normalized.size())
            throw new IllegalArgumentException("duplicate provider routes");
        return transition("persist fan-out route snapshot",
                "UPDATE notification_fanout_request SET policy_version=?, route_resolved=TRUE, "
                        + "resolved_provider_codes=? WHERE tenant_id=? AND id=? AND status='IN_FLIGHT' "
                        + "AND lease_token=? AND route_resolved=FALSE RETURNING " + COLUMNS,
                s -> {
                    s.setString(1, version);
                    s.setArray(2, s.getConnection().createArrayOf("varchar", normalized.toArray()));
                    s.setObject(3, tenantId);
                    s.setObject(4, requestId);
                    s.setObject(5, leaseToken);
                });
    }

    @Override
    public Optional<NotificationFanoutRequest> markCompleted(
            UUID tenantId, UUID requestId, UUID leaseToken, String policyVersion) {
        String version = bounded(policyVersion, NotificationFanoutRequest.MAX_POLICY_VERSION_LENGTH, "policyVersion");
        return transition("complete fan-out request",
                "UPDATE notification_fanout_request SET status='COMPLETED', lease_token=NULL, lease_until=NULL, "
                        + "policy_version=?, last_failure_code='' WHERE tenant_id=? AND id=? AND status='IN_FLIGHT' "
                        + "AND lease_token=? AND route_resolved=TRUE RETURNING " + COLUMNS,
                s -> { s.setString(1, version); s.setObject(2, tenantId); s.setObject(3, requestId); s.setObject(4, leaseToken); });
    }

    @Override
    public Optional<NotificationFanoutRequest> scheduleRetry(
            UUID tenantId, UUID requestId, UUID leaseToken, Instant retryAt, String safeFailureCode) {
        Objects.requireNonNull(retryAt, "retryAt is required");
        String code = bounded(safeFailureCode, NotificationFanoutRequest.MAX_FAILURE_CODE_LENGTH, "safeFailureCode");
        return transition("retry fan-out request",
                "UPDATE notification_fanout_request SET status='RETRY_WAIT', next_attempt_at=?, "
                        + "lease_token=NULL, lease_until=NULL, last_failure_code=? WHERE tenant_id=? AND id=? "
                        + "AND status='IN_FLIGHT' AND lease_token=? RETURNING " + COLUMNS,
                s -> { s.setTimestamp(1, Timestamp.from(retryAt)); s.setString(2, code); s.setObject(3, tenantId); s.setObject(4, requestId); s.setObject(5, leaseToken); });
    }

    @Override
    public Optional<NotificationFanoutRequest> markDead(
            UUID tenantId, UUID requestId, UUID leaseToken, String safeFailureCode) {
        String code = bounded(safeFailureCode, NotificationFanoutRequest.MAX_FAILURE_CODE_LENGTH, "safeFailureCode");
        return transition("dead-letter fan-out request",
                "UPDATE notification_fanout_request SET status='DEAD', lease_token=NULL, lease_until=NULL, "
                        + "last_failure_code=? WHERE tenant_id=? AND id=? AND status='IN_FLIGHT' "
                        + "AND lease_token=? RETURNING " + COLUMNS,
                s -> { s.setString(1, code); s.setObject(2, tenantId); s.setObject(3, requestId); s.setObject(4, leaseToken); });
    }

    private Optional<NotificationFanoutRequest> transition(String operation, String sql, Binder binder) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw failure(operation, e);
        }
    }

    private static NotificationFanoutRequest map(ResultSet row) throws SQLException {
        Timestamp leaseUntil = row.getTimestamp("lease_until");
        java.sql.Array routeArray = row.getArray("resolved_provider_codes");
        List<String> providerCodes = List.of();
        if (routeArray != null) {
            try {
                providerCodes = java.util.Arrays.asList((String[]) routeArray.getArray());
            } finally {
                routeArray.free();
            }
        }
        return new NotificationFanoutRequest(row.getObject("id", UUID.class),
                row.getObject("tenant_id", UUID.class), row.getObject("recipient_id", UUID.class),
                row.getObject("notification_id", UUID.class),
                NotificationFanoutRequest.Status.valueOf(row.getString("status")), row.getInt("attempt_count"),
                row.getTimestamp("created_at").toInstant(), row.getTimestamp("next_attempt_at").toInstant(),
                row.getObject("lease_token", UUID.class), leaseUntil == null ? null : leaseUntil.toInstant(),
                row.getString("policy_version"), providerCodes, row.getBoolean("route_resolved"),
                row.getString("last_failure_code"));
    }

    private static String bounded(String value, int max, String field) {
        Objects.requireNonNull(value, field + " is required");
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > max)
            throw new IllegalArgumentException(field + " must contain 1.." + max + " characters");
        return normalized;
    }

    private static IllegalStateException failure(String operation, SQLException cause) {
        return new IllegalStateException("Failed to " + operation, cause);
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement statement) throws SQLException; }
}
