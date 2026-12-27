package tech.kayys.numou.notification.persistence.jdbc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.postgresql.ds.PGSimpleDataSource;
import tech.kayys.numou.notification.domain.Notification;
import tech.kayys.numou.reliability.outbox.OutboxEntry;
import tech.kayys.numou.reliability.spi.port.JdbcOutboxAppendPort;
import java.sql.PreparedStatement;
import java.sql.Timestamp;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcNotificationRepositoryTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private JdbcNotificationRepository repository;
    private JdbcOutboxAppendPort outboxAppender;
    private final Instant now = Instant.parse("2026-10-28T02:00:00Z");

    @BeforeEach
    void setUp() throws Exception {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        executeMigration(dataSource);
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE platform_outbox (
                        entry_id UUID PRIMARY KEY,
                        event_id UUID NOT NULL UNIQUE,
                        tenant_id UUID NOT NULL,
                        event_type VARCHAR(200) NOT NULL,
                        payload TEXT NOT NULL,
                        created_at TIMESTAMPTZ NOT NULL,
                        available_at TIMESTAMPTZ NOT NULL
                    )
                    """);
        }
        outboxAppender = (connection, entries) -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO platform_outbox
                        (entry_id, event_id, tenant_id, event_type, payload, created_at, available_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (event_id) DO NOTHING
                    """)) {
                for (OutboxEntry entry : entries) {
                    statement.setObject(1, entry.entryId());
                    statement.setObject(2, entry.envelope().metadata().eventId().value());
                    statement.setObject(3, entry.envelope().metadata().tenantId());
                    statement.setString(4, entry.envelope().eventType());
                    statement.setString(5, "test-payload");
                    statement.setTimestamp(6, Timestamp.from(entry.createdAt()));
                    statement.setTimestamp(7, Timestamp.from(entry.availableAt()));
                    statement.executeUpdate();
                }
            }
        };
        repository = new JdbcNotificationRepository(dataSource, outboxAppender);
    }

    @Test
    void duplicateCreateReturnsCanonicalRecordWithoutDuplicateRows() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        Notification first = notification(tenant, recipient, "invoice-1", "Invoice overdue");
        Notification retry = notification(tenant, recipient, "invoice-1", "Invoice overdue");

        Notification stored = repository.createIfAbsent(first);
        Notification duplicate = repository.createIfAbsent(retry);

        assertEquals(first.id(), stored.id());
        assertEquals(first.id(), duplicate.id());
        assertEquals(1, repository.findInbox(tenant, recipient, 100, null).size());
        assertEquals(1, countOutbox(stored.id()));
        assertEquals(1, countFanout(stored.id()));
    }

    @Test
    void concurrentRetriesWithSameIdempotencyKeyReturnOneCanonicalRecord() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        String key = "concurrent-invoice-overdue";
        int callers = 12;
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch start = new CountDownLatch(1);

        UUID canonicalId;
        try (ExecutorService executor = Executors.newFixedThreadPool(callers)) {
            List<Future<Notification>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return repository.createIfAbsent(notification(tenant, recipient, key, "Invoice overdue"));
                }));
            }

            ready.await();
            start.countDown();
            canonicalId = results.getFirst().get().id();
            for (Future<Notification> result : results) {
                assertEquals(canonicalId, result.get().id());
            }
        }

        assertEquals(1, repository.findInbox(tenant, recipient, 100, null).size());
        assertEquals(1, countOutbox(canonicalId));
        assertEquals(1, countFanout(canonicalId));
    }

    @Test
    void outboxAppendFailureRollsBackInboxInsert() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        JdbcNotificationRepository failing = new JdbcNotificationRepository(
                dataSource(), (connection, entries) -> {
                    outboxAppender.append(connection, entries);
                    throw new java.sql.SQLException("simulated append failure");
                });

        assertThrows(IllegalStateException.class,
                () -> failing.createIfAbsent(notification(tenant, recipient, "rollback-event", "Rollback")));
        assertTrue(repository.findInbox(tenant, recipient, 100, null).isEmpty());
        assertEquals(0, countOutboxForTenant(tenant));
        assertEquals(0, countFanoutForTenant(tenant));
    }

    @Test
    void sourceActorPartyIsPersistedAndPartOfIdempotencyFingerprint() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        UUID author = UUID.randomUUID();
        Notification attributed = Notification.create(tenant, recipient, "social.reply",
                "New reply", "A person replied", "post:1", "social-reply-1", author, now);

        Notification stored = repository.createIfAbsent(attributed);

        assertEquals(author, stored.sourceActorPartyId());
        Notification conflictingAuthor = Notification.create(tenant, recipient, "social.reply",
                "New reply", "A person replied", "post:1", "social-reply-1", UUID.randomUUID(), now);
        assertThrows(IdempotencyConflictException.class,
                () -> repository.createIfAbsent(conflictingAuthor));
    }

    @Test
    void reusingKeyForDifferentPayloadIsRejected() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        repository.createIfAbsent(notification(tenant, recipient, "invoice-1", "Invoice overdue"));

        assertThrows(IdempotencyConflictException.class,
                () -> repository.createIfAbsent(notification(tenant, recipient, "invoice-1", "Different payload")));
        assertEquals(1, repository.findInbox(tenant, recipient, 100, null).size());
    }

    @Test
    void idempotencyIsScopedToTenantAndRecipient() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();

        Notification original = repository.createIfAbsent(notification(tenant, recipient, "same-key", "Same title"));
        Notification otherRecipient = repository.createIfAbsent(notification(tenant, UUID.randomUUID(), "same-key", "Same title"));
        Notification otherTenant = repository.createIfAbsent(notification(UUID.randomUUID(), recipient, "same-key", "Same title"));

        assertNotEquals(original.id(), otherRecipient.id());
        assertNotEquals(original.id(), otherTenant.id());
        assertEquals(1, repository.findInbox(tenant, recipient, 100, null).size());
    }

    @Test
    void recipientAndTenantScopePreventCrossScopeReadsAndMutations() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        Notification stored = repository.createIfAbsent(notification(tenant, recipient, "scope-check", "Scope check"));

        assertTrue(repository.findById(tenant, UUID.randomUUID(), stored.id()).isEmpty());
        assertTrue(repository.findById(UUID.randomUUID(), recipient, stored.id()).isEmpty());
        assertTrue(repository.markRead(tenant, UUID.randomUUID(), stored.id(), now.plusSeconds(5)).isEmpty());
        assertFalse(repository.findById(tenant, recipient, stored.id()).orElseThrow().isRead());
    }

    @Test
    void markReadIsIdempotentAndKeepsFirstReadTimestamp() {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        Notification stored = repository.createIfAbsent(notification(tenant, recipient, "read-once", "Read once"));

        Notification firstRead = repository.markRead(tenant, recipient, stored.id(), now.plusSeconds(5)).orElseThrow();
        Notification secondRead = repository.markRead(tenant, recipient, stored.id(), now.plusSeconds(20)).orElseThrow();

        assertEquals(now.plusSeconds(5), firstRead.readAt());
        assertEquals(firstRead.readAt(), secondRead.readAt());
    }

    private long countOutbox(UUID eventId) {
        try (var connection = dataSource().getConnection();
             var statement = connection.prepareStatement("SELECT count(*) FROM platform_outbox WHERE event_id = ?")) {
            statement.setObject(1, eventId);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        } catch (Exception e) {
            throw new IllegalStateException("Unable to count test outbox rows", e);
        }
    }

    private long countFanout(UUID notificationId) {
        try (var connection = dataSource().getConnection();
             var statement = connection.prepareStatement("SELECT count(*) FROM notification_fanout_request WHERE notification_id = ?")) {
            statement.setObject(1, notificationId);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        } catch (Exception e) { throw new IllegalStateException("Unable to count fan-out requests", e); }
    }

    private long countFanoutForTenant(UUID tenantId) {
        try (var connection = dataSource().getConnection();
             var statement = connection.prepareStatement("SELECT count(*) FROM notification_fanout_request WHERE tenant_id = ?")) {
            statement.setObject(1, tenantId);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        } catch (Exception e) { throw new IllegalStateException("Unable to count fan-out requests", e); }
    }

    private long countOutboxForTenant(UUID tenantId) {
        try (var connection = dataSource().getConnection();
             var statement = connection.prepareStatement("SELECT count(*) FROM platform_outbox WHERE tenant_id = ?")) {
            statement.setObject(1, tenantId);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        } catch (Exception e) {
            throw new IllegalStateException("Unable to count test outbox rows", e);
        }
    }

    private DataSource dataSource() {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        return source;
    }

    private Notification notification(UUID tenant, UUID recipient, String key, String title) {
        return Notification.create(tenant, recipient, "test.event", title,
                "Test body", "test:source", key, now);
    }

    private static void executeMigration(DataSource dataSource) throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS platform_outbox CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_push_token_migration_audit CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_fanout_request CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_delivery_job CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_push_device CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_inbox CASCADE");
        }
        for (String migration : List.of(
                "V1__notification_inbox.sql",
                "V2__notification_push_device.sql",
                "V3__notification_delivery_jobs.sql",
                "V4__notification_push_token_encryption.sql",
                "V5__notification_push_token_migration_audit.sql",
                "V6__social_graph_delivery_suppression.sql",
                "V7__notification_fanout_requests.sql",
                "V8__notification_fanout_route_snapshot.sql")) {
            String sql;
            try (var stream = JdbcNotificationRepositoryTest.class
                    .getResourceAsStream("/db/migration/" + migration)) {
                if (stream == null) throw new IllegalStateException("Notification migration resource missing: " + migration);
                sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                for (String command : sql.split(";")) if (!command.isBlank()) statement.execute(command);
            }
        }
    }
}
