package tech.kayys.numou.notification.persistence.jdbc;

import tech.kayys.numou.notification.application.port.NotificationRepository;
import tech.kayys.numou.notification.domain.Notification;
import tech.kayys.numou.notification.domain.event.NotificationCreatedEvent;
import tech.kayys.numou.event.domain.EventEnvelope;
import tech.kayys.numou.event.domain.identifier.EventId;
import tech.kayys.numou.event.domain.valueobject.EventMetadata;
import tech.kayys.numou.reliability.outbox.OutboxEntry;
import tech.kayys.numou.reliability.spi.port.JdbcOutboxAppendPort;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL JDBC adapter. Every read/mutation is tenant- and recipient-scoped;
 * uniqueness is enforced by the database to make concurrent retries safe.
 */
public final class JdbcNotificationRepository implements NotificationRepository {
    private static final String COLUMNS =
            "id, tenant_id, recipient_id, notification_type, title, body, source_reference, " +
            "idempotency_key, created_at, read_at, source_actor_party_id";
    private final DataSource dataSource;
    private final JdbcOutboxAppendPort outboxAppender;

    public JdbcNotificationRepository(DataSource dataSource, JdbcOutboxAppendPort outboxAppender) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource is required");
        this.outboxAppender = Objects.requireNonNull(outboxAppender, "canonical Reliability outbox appender is required");
    }

    @Override
    public Notification createIfAbsent(Notification notification) {
        Objects.requireNonNull(notification, "notification is required");
        String insert = """
                INSERT INTO notification_inbox
                    (id, tenant_id, recipient_id, notification_type, title, body,
                     source_reference, idempotency_key, created_at, read_at, source_actor_party_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, recipient_id, idempotency_key) DO NOTHING
                """;
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                int inserted;
                try (PreparedStatement statement = connection.prepareStatement(insert)) {
                    statement.setObject(1, notification.id());
                    statement.setObject(2, notification.tenantId());
                    statement.setObject(3, notification.recipientId());
                    statement.setString(4, notification.type());
                    statement.setString(5, notification.title());
                    statement.setString(6, notification.body());
                    statement.setString(7, notification.sourceReference());
                    statement.setString(8, notification.idempotencyKey());
                    statement.setTimestamp(9, Timestamp.from(notification.createdAt()));
                    if (notification.readAt() == null) statement.setNull(10, Types.TIMESTAMP_WITH_TIMEZONE);
                    else statement.setTimestamp(10, Timestamp.from(notification.readAt()));
                    statement.setObject(11, notification.sourceActorPartyId());
                    inserted = statement.executeUpdate();
                }

                Notification canonical = findByIdempotencyKey(connection, notification.tenantId(),
                        notification.recipientId(), notification.idempotencyKey())
                        .orElseThrow(() -> new SQLException("notification insert/read-back invariant failed"));
                if (!sameRequest(canonical, notification)) {
                    throw new IdempotencyConflictException(
                            "idempotency key was already used for a different notification request");
                }

                // The stable notification ID is also the event ID. Only the transaction
                // that wins the inbox insert emits the event; retries cannot duplicate it.
                if (inserted == 1) {
                    EventMetadata metadata = new EventMetadata(
                            EventId.of(notification.id()), null, null, notification.tenantId(),
                            null, null, notification.createdAt().toString(), null);
                    EventEnvelope<NotificationCreatedEvent> envelope = EventEnvelope.of(metadata,
                            new NotificationCreatedEvent(notification.id(), notification.tenantId(),
                                    notification.recipientId(), notification.type(), notification.createdAt()));
                    OutboxEntry entry = new OutboxEntry(notification.id(), envelope,
                            notification.createdAt(), notification.createdAt(), 0, false, null);
                    outboxAppender.append(connection, List.of(entry));
                    // Durable delivery intent shares the inbox + platform-outbox transaction.
                    try (PreparedStatement fanout = connection.prepareStatement("""
                            INSERT INTO notification_fanout_request
                                (id, tenant_id, recipient_id, notification_id, status, attempt_count,
                                 created_at, next_attempt_at)
                            VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?)
                            ON CONFLICT (tenant_id, notification_id) DO NOTHING
                            """)) {
                        fanout.setObject(1, notification.id());
                        fanout.setObject(2, notification.tenantId());
                        fanout.setObject(3, notification.recipientId());
                        fanout.setObject(4, notification.id());
                        fanout.setTimestamp(5, Timestamp.from(notification.createdAt()));
                        fanout.setTimestamp(6, Timestamp.from(notification.createdAt()));
                        if (fanout.executeUpdate() != 1) {
                            throw new SQLException("fan-out request insert invariant failed");
                        }
                    }
                }

                connection.commit();
                return canonical;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw persistenceFailure("create notification", e);
        }
    }

    @Override
    public List<Notification> findInbox(UUID tenantId, UUID recipientId, int limit, Instant beforeCreatedAt) {
        requireScope(tenantId, recipientId);
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("limit must be between 1 and 100");
        String sql = "SELECT " + COLUMNS + " FROM notification_inbox " +
                "WHERE tenant_id = ? AND recipient_id = ? " +
                (beforeCreatedAt == null ? "" : "AND created_at < ? ") +
                "ORDER BY created_at DESC, id DESC LIMIT ?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, tenantId);
            statement.setObject(2, recipientId);
            int index = 3;
            if (beforeCreatedAt != null) statement.setTimestamp(index++, Timestamp.from(beforeCreatedAt));
            statement.setInt(index, limit);
            try (ResultSet rows = statement.executeQuery()) {
                List<Notification> result = new ArrayList<>();
                while (rows.next()) result.add(map(rows));
                return List.copyOf(result);
            }
        } catch (SQLException e) {
            throw persistenceFailure("list notification inbox", e);
        }
    }

    @Override
    public Optional<Notification> findById(UUID tenantId, UUID recipientId, UUID notificationId) {
        requireScope(tenantId, recipientId);
        String sql = "SELECT " + COLUMNS + " FROM notification_inbox WHERE tenant_id = ? AND recipient_id = ? AND id = ?";
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, tenantId);
            statement.setObject(2, recipientId);
            statement.setObject(3, notificationId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw persistenceFailure("find notification", e);
        }
    }

    @Override
    public Optional<Notification> markRead(UUID tenantId, UUID recipientId, UUID notificationId, Instant readAt) {
        requireScope(tenantId, recipientId);
        Objects.requireNonNull(notificationId, "notificationId is required");
        Objects.requireNonNull(readAt, "readAt is required");
        String sql = "UPDATE notification_inbox SET read_at = COALESCE(read_at, ?) " +
                "WHERE tenant_id = ? AND recipient_id = ? AND id = ? RETURNING " + COLUMNS;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(readAt));
            statement.setObject(2, tenantId);
            statement.setObject(3, recipientId);
            statement.setObject(4, notificationId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw persistenceFailure("mark notification read", e);
        }
    }

    private static boolean sameRequest(Notification a, Notification b) {
        return a.tenantId().equals(b.tenantId())
                && a.recipientId().equals(b.recipientId())
                && a.type().equals(b.type())
                && a.title().equals(b.title())
                && a.body().equals(b.body())
                && a.sourceReference().equals(b.sourceReference())
                && Objects.equals(a.sourceActorPartyId(), b.sourceActorPartyId());
    }

    private Optional<Notification> findByIdempotencyKey(
            Connection connection, UUID tenantId, UUID recipientId, String key) throws SQLException {
        String sql = "SELECT " + COLUMNS + " FROM notification_inbox " +
                "WHERE tenant_id = ? AND recipient_id = ? AND idempotency_key = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, tenantId);
            statement.setObject(2, recipientId);
            statement.setString(3, key);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(map(rows)) : Optional.empty();
            }
        }
    }

    private static Notification map(ResultSet row) throws SQLException {
        Timestamp readAt = row.getTimestamp("read_at");
        return new Notification(
                row.getObject("id", UUID.class),
                row.getObject("tenant_id", UUID.class),
                row.getObject("recipient_id", UUID.class),
                row.getString("notification_type"),
                row.getString("title"),
                row.getString("body"),
                row.getString("source_reference"),
                row.getString("idempotency_key"),
                row.getTimestamp("created_at").toInstant(),
                readAt == null ? null : readAt.toInstant(),
                row.getObject("source_actor_party_id", UUID.class));
    }

    private static void requireScope(UUID tenantId, UUID recipientId) {
        Objects.requireNonNull(tenantId, "tenantId is required");
        Objects.requireNonNull(recipientId, "recipientId is required");
    }

    private static IllegalStateException persistenceFailure(String operation, SQLException cause) {
        return new IllegalStateException("Failed to " + operation, cause);
    }
}