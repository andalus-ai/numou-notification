package tech.kayys.numou.notification.persistence.jdbc;

import tech.kayys.numou.notification.application.NotificationFanoutOperationsService;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.Cursor;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.DeadLetter;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.DeadLetterPage;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayCommand;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayResult;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped PostgreSQL dead-letter queries and atomic replay/audit persistence. */
public final class JdbcNotificationFanoutOperationsRepository implements NotificationFanoutOperationsRepository {
    private final DataSource dataSource;

    public JdbcNotificationFanoutOperationsRepository(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource is required");
    }

    @Override
    public DeadLetterPage listDeadLetters(UUID tenantId, Cursor cursor, int limit) {
        Objects.requireNonNull(tenantId, "tenantId is required");
        if (cursor != null && !tenantId.equals(cursor.tenantId())) throw new IllegalArgumentException("cursor tenant does not match query tenant");
        if (limit < 1 || limit > 101) throw new IllegalArgumentException("limit must be 1..101");
        String sql = """
                SELECT id, notification_id, status, attempt_count, created_at, next_attempt_at,
                       last_failure_code, route_resolved, policy_version, resolved_provider_codes
                FROM notification_fanout_request
                WHERE tenant_id = ? AND status = 'DEAD'
                  AND (? IS NULL OR created_at < ? OR (created_at = ? AND id < ?))
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, tenantId);
            if (cursor == null) {
                statement.setNull(2, Types.TIMESTAMP_WITH_TIMEZONE);
                statement.setNull(3, Types.TIMESTAMP_WITH_TIMEZONE);
                statement.setNull(4, Types.TIMESTAMP_WITH_TIMEZONE);
                statement.setNull(5, Types.OTHER);
            } else {
                statement.setTimestamp(2, Timestamp.from(cursor.createdAt()));
                statement.setTimestamp(3, Timestamp.from(cursor.createdAt()));
                statement.setTimestamp(4, Timestamp.from(cursor.createdAt()));
                statement.setObject(5, cursor.id());
            }
            statement.setInt(6, limit);
            List<DeadLetter> items = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) items.add(mapDeadLetter(rows));
            }
            Cursor next = items.size() == limit
                    ? new Cursor(tenantId, items.getLast().createdAt(), items.getLast().id()) : null;
            return new DeadLetterPage(items, next);
        } catch (SQLException failure) {
            throw persistenceFailure("list notification fan-out dead letters", failure);
        }
    }

    @Override
    public ReplayResult replay(ReplayCommand command) {
        Objects.requireNonNull(command, "command is required");
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                Optional<ReplayResult> prior = findPriorOperation(connection, command);
                if (prior.isPresent()) {
                    connection.commit();
                    return prior.get();
                }

                PreviousState previous = lockDeadRequest(connection, command.tenantId(), command.requestId());
                if (previous == null) {
                    Optional<ReplayResult> raced = findPriorOperation(connection, command);
                    if (raced.isPresent()) {
                        connection.commit();
                        return raced.get();
                    }
                    connection.rollback();
                    throw new NotificationFanoutOperationsService.NotificationFanoutNotFoundException();
                }

                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE notification_fanout_request
                        SET status = 'PENDING', attempt_count = 0, next_attempt_at = ?,
                            lease_token = NULL, lease_until = NULL, last_failure_code = ''
                        WHERE tenant_id = ? AND id = ? AND status = 'DEAD'
                        """)) {
                    update.setTimestamp(1, Timestamp.from(command.occurredAt()));
                    update.setObject(2, command.tenantId());
                    update.setObject(3, command.requestId());
                    if (update.executeUpdate() != 1) {
                        connection.rollback();
                        throw new NotificationFanoutOperationsService.NotificationFanoutNotFoundException();
                    }
                }

                try (PreparedStatement audit = connection.prepareStatement("""
                        INSERT INTO notification_fanout_replay_audit
                            (id, tenant_id, request_id, operation_id, actor_id, action, reason,
                             previous_attempt_count, previous_failure_code, previous_route_resolved,
                             previous_policy_version, created_at)
                        VALUES (?, ?, ?, ?, ?, 'REPLAY_PRESERVE_ROUTE', ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (tenant_id, operation_id) DO NOTHING
                        """)) {
                    audit.setObject(1, UUID.randomUUID());
                    audit.setObject(2, command.tenantId());
                    audit.setObject(3, command.requestId());
                    audit.setObject(4, command.operationId());
                    audit.setObject(5, command.actorId());
                    audit.setString(6, command.reason());
                    audit.setInt(7, previous.attemptCount());
                    audit.setString(8, previous.failureCode());
                    audit.setBoolean(9, previous.routeResolved());
                    audit.setString(10, previous.policyVersion());
                    audit.setTimestamp(11, Timestamp.from(command.occurredAt()));
                    if (audit.executeUpdate() != 1) {
                        connection.rollback();
                        throw new NotificationFanoutOperationsService.NotificationReplayIdempotencyConflictException();
                    }
                }

                connection.commit();
                return new ReplayResult(command.requestId(), command.operationId(), false);
            } catch (SQLException | RuntimeException failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof SQLException sql && isUniqueViolation(sql)) {
                    throw new NotificationFanoutOperationsService.NotificationReplayIdempotencyConflictException();
                }
                throw failure;
            } finally {
                try { connection.setAutoCommit(autoCommit); } catch (SQLException ignored) { /* connection closes */ }
            }
        } catch (SQLException failure) {
            throw persistenceFailure("replay notification fan-out dead letter", failure);
        }
    }

    private Optional<ReplayResult> findPriorOperation(Connection connection, ReplayCommand command) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT request_id, actor_id, reason
                FROM notification_fanout_replay_audit
                WHERE tenant_id = ? AND operation_id = ?
                """)) {
            statement.setObject(1, command.tenantId());
            statement.setObject(2, command.operationId());
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) return Optional.empty();
                boolean same = command.requestId().equals(row.getObject("request_id", UUID.class))
                        && command.actorId().equals(row.getObject("actor_id", UUID.class))
                        && command.reason().equals(row.getString("reason"));
                if (!same) throw new NotificationFanoutOperationsService.NotificationReplayIdempotencyConflictException();
                return Optional.of(new ReplayResult(command.requestId(), command.operationId(), true));
            }
        }
    }

    private PreviousState lockDeadRequest(Connection connection, UUID tenantId, UUID requestId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT attempt_count, last_failure_code, route_resolved, policy_version
                FROM notification_fanout_request
                WHERE tenant_id = ? AND id = ? AND status = 'DEAD'
                FOR UPDATE
                """)) {
            statement.setObject(1, tenantId);
            statement.setObject(2, requestId);
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? new PreviousState(row.getInt("attempt_count"), row.getString("last_failure_code"),
                        row.getBoolean("route_resolved"), row.getString("policy_version")) : null;
            }
        }
    }

    private static DeadLetter mapDeadLetter(ResultSet row) throws SQLException {
        java.sql.Array routes = row.getArray("resolved_provider_codes");
        List<String> providers = List.of();
        if (routes != null) {
            try { providers = Arrays.asList((String[]) routes.getArray()); }
            finally { routes.free(); }
        }
        return new DeadLetter(row.getObject("id", UUID.class), row.getObject("notification_id", UUID.class),
                row.getString("status"), row.getInt("attempt_count"), row.getTimestamp("created_at").toInstant(),
                row.getTimestamp("next_attempt_at").toInstant(), row.getString("last_failure_code"),
                row.getBoolean("route_resolved"), row.getString("policy_version"), providers);
    }

    private static boolean isUniqueViolation(SQLException failure) {
        return "23505".equals(failure.getSQLState());
    }

    private static IllegalStateException persistenceFailure(String operation, SQLException cause) {
        return new IllegalStateException("Failed to " + operation, cause);
    }

    private record PreviousState(int attemptCount, String failureCode, boolean routeResolved, String policyVersion) { }
}
