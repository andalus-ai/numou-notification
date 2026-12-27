package tech.kayys.numou.notification.persistence.jdbc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcNotificationFanoutRouteSnapshotTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private JdbcNotificationFanoutRequestRepository repository;
    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");

    @BeforeEach
    void setUp() throws Exception {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS notification_fanout_request CASCADE");
            statement.execute("DROP TABLE IF EXISTS notification_inbox CASCADE");
            statement.execute("""
                    CREATE TABLE notification_inbox (
                        id UUID NOT NULL, tenant_id UUID NOT NULL, recipient_id UUID NOT NULL,
                        CONSTRAINT notification_inbox_id_tenant_recipient UNIQUE (id, tenant_id, recipient_id)
                    )
                    """);
        }
        executeMigration(dataSource, "V7__notification_fanout_requests.sql");
        executeMigration(dataSource, "V8__notification_fanout_route_snapshot.sql");
        repository = new JdbcNotificationFanoutRequestRepository(dataSource);
    }

    @Test
    void routeSnapshotSurvivesRetryAndLeaseReclaimWithoutReResolution() throws Exception {
        UUID tenant = UUID.randomUUID(), recipient = UUID.randomUUID(), notification = UUID.randomUUID();
        insertRequest(tenant, recipient, notification);

        UUID firstLease = UUID.randomUUID();
        var claimed = repository.claimDue(now, now.plusSeconds(5), 10, firstLease).getFirst();
        var resolved = repository.markResolved(tenant, notification, firstLease, "tenant-policy-v8",
                List.of("FCM", "APNS")).orElseThrow();
        assertTrue(resolved.routeResolved());
        assertEquals(List.of("FCM", "APNS"), resolved.resolvedProviderCodes());

        repository.scheduleRetry(tenant, notification, firstLease, now.plusSeconds(60), "delivery_job_enqueue_failed");

        UUID secondLease = UUID.randomUUID();
        var retryClaim = repository.claimDue(now.plusSeconds(60), now.plusSeconds(90), 10, secondLease).getFirst();
        assertTrue(retryClaim.routeResolved());
        assertEquals("tenant-policy-v8", retryClaim.policyVersion());
        assertEquals(List.of("FCM", "APNS"), retryClaim.resolvedProviderCodes());

        assertTrue(repository.markResolved(tenant, notification, secondLease, "changed-policy-v9",
                List.of("WEB_PUSH")).isEmpty());
        var completed = repository.markCompleted(tenant, notification, secondLease, retryClaim.policyVersion()).orElseThrow();
        assertEquals(List.of("FCM", "APNS"), completed.resolvedProviderCodes());
        assertEquals("tenant-policy-v8", completed.policyVersion());
    }

    @Test
    void staleLeaseCannotPersistRouteSnapshot() throws Exception {
        UUID tenant = UUID.randomUUID(), recipient = UUID.randomUUID(), notification = UUID.randomUUID();
        insertRequest(tenant, recipient, notification);
        UUID oldLease = UUID.randomUUID();
        repository.claimDue(now, now.plusSeconds(5), 10, oldLease);
        UUID currentLease = UUID.randomUUID();
        repository.claimDue(now.plusSeconds(6), now.plusSeconds(20), 10, currentLease);

        assertTrue(repository.markResolved(tenant, notification, oldLease, "policy-v1", List.of("FCM")).isEmpty());
        assertTrue(repository.markResolved(tenant, notification, currentLease, "policy-v1", List.of("FCM")).isPresent());
    }

    private void insertRequest(UUID tenant, UUID recipient, UUID notification) throws Exception {
        try (var connection = dataSource().getConnection()) {
            try (var statement = connection.prepareStatement(
                    "INSERT INTO notification_inbox (id, tenant_id, recipient_id) VALUES (?, ?, ?)")) {
                statement.setObject(1, notification); statement.setObject(2, tenant); statement.setObject(3, recipient);
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("""
                    INSERT INTO notification_fanout_request
                        (id, tenant_id, recipient_id, notification_id, status, attempt_count, created_at, next_attempt_at)
                    VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?)
                    """)) {
                statement.setObject(1, notification); statement.setObject(2, tenant); statement.setObject(3, recipient);
                statement.setObject(4, notification); statement.setTimestamp(5, java.sql.Timestamp.from(now));
                statement.setTimestamp(6, java.sql.Timestamp.from(now)); statement.executeUpdate();
            }
        }
    }

    private void executeMigration(DataSource dataSource, String name) throws Exception {
        String sql;
        try (var stream = getClass().getResourceAsStream("/db/migration/" + name)) {
            if (stream == null) throw new IllegalStateException("Migration missing: " + name);
            sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            for (String command : sql.split(";")) if (!command.isBlank()) statement.execute(command);
        }
    }

    private DataSource dataSource() {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        return source;
    }
}
