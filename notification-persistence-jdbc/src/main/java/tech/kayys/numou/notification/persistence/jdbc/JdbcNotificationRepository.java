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
