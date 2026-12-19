package tech.kayys.numou.notification.persistence.jdbc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.notification.domain.NotificationFanoutRequest;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcNotificationFanoutRequestRepositoryTest {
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
    void concurrentWorkersClaimDistinctRequestsAndExpiredLeasesAreReclaimed() throws Exception {
        var first = insert(UUID.randomUUID(), UUID.randomUUID());
        var second = insert(UUID.randomUUID(), UUID.randomUUID());
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> {
                ready.countDown(); start.await();
                return repository.claimDue(now, now.plusSeconds(5), 1, UUID.randomUUID());
            });
            var b = executor.submit(() -> {
                ready.countDown(); start.await();
                return repository.claimDue(now, now.plusSeconds(5), 1, UUID.randomUUID());
            });
            ready.await();
            start.countDown();
            var aClaim = a.get().getFirst();
            var bClaim = b.get().getFirst();
            assertNotEquals(aClaim.id(), bClaim.id());
            assertTrue(List.of(first.id(), second.id()).contains(aClaim.id()));
            assertTrue(List.of(first.id(), second.id()).contains(bClaim.id()));
        }

        var reclaimed = repository.claimDue(now.plusSeconds(6), now.plusSeconds(20), 10, UUID.randomUUID());
        assertEquals(2, reclaimed.size());
        assertTrue(reclaimed.stream().allMatch(request -> request.attemptCount() == 2));
    }

    @Test
    void transitionsRequireCurrentTenantAndLeaseToken() throws Exception {
        var request = insert(UUID.randomUUID(), UUID.randomUUID());
        var firstLease = UUID.randomUUID();
        repository.claimDue(now, now.plusSeconds(5), 10, firstLease);

        var secondLease = UUID.randomUUID();
        var reclaimed = repository.claimDue(now.plusSeconds(6), now.plusSeconds(20), 10, secondLease).getFirst();
        assertTrue(repository.markCompleted(request.tenantId(), request.id(), firstLease, "policy-v1").isEmpty());
        assertTrue(repository.markCompleted(UUID.randomUUID(), request.id(), secondLease, "policy-v1").isEmpty());

        assertTrue(repository.markResolved(request.tenantId(), request.id(), secondLease, "policy-v1", List.of("FCM")).isPresent());
        var completed = repository.markCompleted(request.tenantId(), request.id(), secondLease, "policy-v1").orElseThrow();
        assertEquals(NotificationFanoutRequest.Status.COMPLETED, completed.status());
        assertEquals("policy-v1", completed.policyVersion());
        assertNull(completed.leaseToken());
    }

    @Test
    void retryWaitHonorsDueTimeAndDeadLetterIsTerminal() throws Exception {
        var request = insert(UUID.randomUUID(), UUID.randomUUID());
        var firstLease = UUID.randomUUID();
        repository.claimDue(now, now.plusSeconds(30), 10, firstLease);

        var retry = repository.scheduleRetry(request.tenantId(), request.id(), firstLease,
                now.plusSeconds(60), "resolver_timeout").orElseThrow();
        assertEquals(NotificationFanoutRequest.Status.RETRY_WAIT, retry.status());
        assertEquals("resolver_timeout", retry.lastFailureCode());
        assertTrue(repository.claimDue(now.plusSeconds(59), now.plusSeconds(90), 10, UUID.randomUUID()).isEmpty());

        var nextLease = UUID.randomUUID();
        repository.claimDue(now.plusSeconds(60), now.plusSeconds(90), 10, nextLease);
        var dead = repository.markDead(request.tenantId(), request.id(), nextLease, "policy_unavailable").orElseThrow();
        assertEquals(NotificationFanoutRequest.Status.DEAD, dead.status());
        assertTrue(repository.claimDue(now.plusSeconds(120), now.plusSeconds(150), 10, UUID.randomUUID()).isEmpty());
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

    private NotificationFanoutRequest insert(UUID tenant, UUID recipient) throws Exception {
        UUID id = UUID.randomUUID();
        try (var connection = dataSource().getConnection()) {
            try (var statement = connection.prepareStatement(
                    "INSERT INTO notification_inbox (id, tenant_id, recipient_id) VALUES (?, ?, ?)")) {
                statement.setObject(1, id);
                statement.setObject(2, tenant);
                statement.setObject(3, recipient);
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("""
                    INSERT INTO notification_fanout_request
                        (id, tenant_id, recipient_id, notification_id, status, attempt_count, created_at, next_attempt_at)
                    VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?)
                    """)) {
                statement.setObject(1, id);
                statement.setObject(2, tenant);
                statement.setObject(3, recipient);
                statement.setObject(4, id);
                statement.setTimestamp(5, java.sql.Timestamp.from(now));
                statement.setTimestamp(6, java.sql.Timestamp.from(now));
                statement.executeUpdate();
            }
        }
        return NotificationFanoutRequest.pending(tenant, recipient, id, now);
    }

    private DataSource dataSource() {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        return source;
    }
}
