package tech.kayys.numou.notification.persistence.jdbc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.notification.application.NotificationFanoutOperationsService;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayCommand;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcNotificationFanoutOperationsRepositoryTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private final Instant now = Instant.now().minusSeconds(3600);
    private JdbcNotificationFanoutOperationsRepository repository;
    private DataSource dataSource;

    @BeforeEach
    void setUp() throws Exception {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        dataSource = source;
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS notification_fanout_replay_audit CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_fanout_request CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_inbox CASCADE");
            statement.execute("""
                    CREATE TABLE notification_inbox (
                        id UUID NOT NULL, tenant_id UUID NOT NULL, recipient_id UUID NOT NULL,
                        CONSTRAINT notification_inbox_id_tenant_recipient UNIQUE (id, tenant_id, recipient_id)
                    )
                    """);
        }
        executeMigration("V7__notification_fanout_requests.sql");
        executeMigration("V8__notification_fanout_route_snapshot.sql");
        executeMigration("V9__notification_fanout_operator_replay_audit.sql");
        repository = new JdbcNotificationFanoutOperationsRepository(source);
    }

    @Test
    void deadLetterListingIsTenantScopedAndContainsOnlyOperationalMetadata() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID otherTenant = UUID.randomUUID();
        var own = insertDead(tenant, UUID.randomUUID(), UUID.randomUUID());
        insertDead(otherTenant, UUID.randomUUID(), UUID.randomUUID());

        var page = repository.listDeadLetters(tenant, null, 10);
        assertEquals(1, page.items().size());
        assertEquals(own.requestId(), page.items().getFirst().id());
        assertEquals("DEAD", page.items().getFirst().status());
        assertEquals(List.of("FCM", "APNS"), page.items().getFirst().providerCodes());
    }

    @Test
    void replayIsAtomicIdempotentAndPreservesRouteSnapshot() throws Exception {
        UUID tenant = UUID.randomUUID(), actor = UUID.randomUUID(), operation = UUID.randomUUID();
        var row = insertDead(tenant, UUID.randomUUID(), UUID.randomUUID());
        var command = new ReplayCommand(tenant, row.requestId(), operation, actor, "approved after investigation");

        var first = repository.replay(command);
        assertFalse(first.alreadyApplied());
        var repeated = repository.replay(command);
        assertTrue(repeated.alreadyApplied());

        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement("""
                     SELECT status, attempt_count, route_resolved, policy_version, resolved_provider_codes
                     FROM notification_fanout_request WHERE tenant_id = ? AND id = ?
                     """)) {
            statement.setObject(1, tenant);
            statement.setObject(2, row.requestId());
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals("PENDING", result.getString("status"));
                assertEquals(0, result.getInt("attempt_count"));
                assertTrue(result.getBoolean("route_resolved"));
                assertEquals("policy-v8", result.getString("policy_version"));
                assertArrayEquals(new String[]{"FCM", "APNS"}, (String[]) result.getArray("resolved_provider_codes").getArray());
            }
        }
        assertEquals(1, countAudit(tenant, operation));
    }

    @Test
    void reusingOperationIdForAnotherCommandConflicts() throws Exception {
        UUID tenant = UUID.randomUUID(), actor = UUID.randomUUID(), operation = UUID.randomUUID();
        var first = insertDead(tenant, UUID.randomUUID(), UUID.randomUUID());
        var second = insertDead(tenant, UUID.randomUUID(), UUID.randomUUID());
        repository.replay(new ReplayCommand(tenant, first.requestId(), operation, actor, "approved"));
        assertThrows(NotificationFanoutOperationsService.NotificationReplayIdempotencyConflictException.class,
                () -> repository.replay(new ReplayCommand(tenant, second.requestId(), operation, actor, "approved")));
    }

    @Test
    void concurrentDuplicateReplayProducesOneTransitionAndOneAudit() throws Exception {
        UUID tenant = UUID.randomUUID(), actor = UUID.randomUUID(), operation = UUID.randomUUID();
        var row = insertDead(tenant, UUID.randomUUID(), UUID.randomUUID());
        var command = new ReplayCommand(tenant, row.requestId(), operation, actor, "approved once");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { ready.countDown(); start.await(); return repository.replay(command); });
            var second = executor.submit(() -> { ready.countDown(); start.await(); return repository.replay(command); });
            ready.await();
            start.countDown();
            var a = first.get();
            var b = second.get();
            assertEquals(row.requestId(), a.requestId());
            assertEquals(row.requestId(), b.requestId());
            assertNotEquals(a.alreadyApplied(), b.alreadyApplied());
        }
        assertEquals(1, countAudit(tenant, operation));
    }

    @Test
    void auditFailureRollsBackDeadToPendingTransition() throws Exception {
        UUID tenant = UUID.randomUUID();
        var row = insertDead(tenant, UUID.randomUUID(), UUID.randomUUID());
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE notification_fanout_replay_audit");
        }
        assertThrows(IllegalStateException.class, () -> repository.replay(
                new ReplayCommand(tenant, row.requestId(), UUID.randomUUID(), UUID.randomUUID(), "approved")));
        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT status FROM notification_fanout_request WHERE tenant_id = ? AND id = ?")) {
            statement.setObject(1, tenant);
            statement.setObject(2, row.requestId());
            try (var result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals("DEAD", result.getString(1));
            }
        }
    }

    private Row insertDead(UUID tenant, UUID recipient, UUID notification) throws Exception {
        UUID request = UUID.randomUUID();
        try (var connection = dataSource.getConnection()) {
            try (var statement = connection.prepareStatement(
                    "INSERT INTO notification_inbox (id, tenant_id, recipient_id) VALUES (?, ?, ?)")) {
                statement.setObject(1, notification); statement.setObject(2, tenant); statement.setObject(3, recipient);
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("""
                    INSERT INTO notification_fanout_request
                        (id, tenant_id, recipient_id, notification_id, status, attempt_count, created_at,
                         next_attempt_at, policy_version, route_resolved, resolved_provider_codes, last_failure_code)
                    VALUES (?, ?, ?, ?, 'DEAD', 4, ?, ?, 'policy-v8', TRUE, ARRAY['FCM','APNS']::VARCHAR(40)[], 'provider_unavailable')
                    """)) {
                statement.setObject(1, request); statement.setObject(2, tenant); statement.setObject(3, recipient);
                statement.setObject(4, notification); statement.setTimestamp(5, java.sql.Timestamp.from(now));
                statement.setTimestamp(6, java.sql.Timestamp.from(now)); statement.executeUpdate();
            }
        }
        return new Row(request);
    }

    private long countAudit(UUID tenant, UUID operation) throws Exception {
        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT count(*) FROM notification_fanout_replay_audit WHERE tenant_id = ? AND operation_id = ?")) {
            statement.setObject(1, tenant); statement.setObject(2, operation);
            try (var result = statement.executeQuery()) { result.next(); return result.getLong(1); }
        }
    }

    private void executeMigration(String name) throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream("/db/migration/" + name)) {
            if (stream == null) throw new IllegalStateException("Migration missing: " + name);
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            for (String command : sql.split(";")) if (!command.isBlank()) statement.execute(command);
        }
    }

    private record Row(UUID requestId) { }
}
