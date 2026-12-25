package tech.kayys.numou.notification.persistence.jdbc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.notification.application.port.PushTokenProtector;
import tech.kayys.numou.notification.domain.PushDevice;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcPushTokenCiphertextRotatorTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private MutableKeys keys;
    private AesGcmPushTokenProtector protector;
    private JdbcPushDeviceRepository devices;
    private PGSimpleDataSource dataSource;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        executeMigration(dataSource);

        keys = new MutableKeys();
        protector = new AesGcmPushTokenProtector(keys);
        devices = new JdbcPushDeviceRepository(dataSource, protector);
    }

    @Test
    void rotatesOnlyBoundedRowsAndCanResumeAfterEachBatch() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        var first = devices.registerOrRefresh(device(tenant, recipient, "token-one", 1));
        var second = devices.registerOrRefresh(device(tenant, recipient, "token-two", 2));

        String oldCiphertext = ciphertext(first.id());
        keys.activate("key-v2");

        JdbcPushTokenCiphertextRotator rotator =
                new JdbcPushTokenCiphertextRotator(dataSource, protector, keys);

        var firstBatch = rotator.rotateBatch(1, false);
        assertEquals(1, firstBatch.scannedRows());
        assertEquals(1, firstBatch.rotatedRows());
        assertEquals(1, firstBatch.eligibleRowsRemaining());
        assertFalse(firstBatch.complete());
        assertEquals("token-one", protector.reveal(
                tenant, recipient, "key-v2", ciphertext(first.id())));
        assertNotEquals(oldCiphertext, ciphertext(first.id()));

        var secondBatch = rotator.rotateBatch(1, false);
        assertEquals(1, secondBatch.rotatedRows());
        assertEquals(0, secondBatch.eligibleRowsRemaining());
        assertTrue(secondBatch.complete());

        assertEquals("token-one", devices.findActiveByRecipient(tenant, recipient).stream()
                .filter(d -> d.id().equals(first.id())).findFirst().orElseThrow().token());
        assertEquals("token-two", devices.findActiveByRecipient(tenant, recipient).stream()
                .filter(d -> d.id().equals(second.id())).findFirst().orElseThrow().token());
        assertEquals("key-v2", keyId(first.id()));
        assertEquals("key-v2", keyId(second.id()));

        var repeated = rotator.rotateBatch(1, false);
        assertEquals(0, repeated.rotatedRows());
        assertTrue(repeated.complete());
    }

    @Test
    void dryRunCountsCandidatesWithoutChangingCiphertext() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        var device = devices.registerOrRefresh(device(tenant, recipient, "dry-run-token", 1));
        String before = ciphertext(device.id());
        keys.activate("key-v2");

        var result = new JdbcPushTokenCiphertextRotator(dataSource, protector, keys)
                .rotateBatch(100, true);

        assertTrue(result.dryRun());
        assertEquals(0, result.rotatedRows());
        assertEquals(1, result.eligibleRowsRemaining());
        assertFalse(result.complete());
        assertEquals(before, ciphertext(device.id()));
        assertEquals("key-v1", keyId(device.id()));
    }

    @Test
    void failedHistoricalKeyLookupRollsBackWholeBatchWithoutLeakingSecrets() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        var device = devices.registerOrRefresh(device(tenant, recipient, "never-log-this-token", 1));
        String before = ciphertext(device.id());
        keys.activate("key-v2");
        keys.remove("key-v1");

        var failure = assertThrows(IllegalStateException.class, () ->
                new JdbcPushTokenCiphertextRotator(dataSource, protector, keys).rotateBatch(10, false));

        assertFalse(failure.getMessage().contains("never-log-this-token"));
        assertEquals(before, ciphertext(device.id()));
        assertEquals("key-v1", keyId(device.id()));
    }


    @Test
    void concurrentWorkersRotateDisjointRowsAndEventuallyDrainCandidates() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID recipient = UUID.randomUUID();
        for (int i = 0; i < 24; i++) {
            devices.registerOrRefresh(device(tenant, recipient, "concurrent-token-" + i, i + 1));
        }
        keys.activate("key-v2");

        JdbcPushTokenCiphertextRotator rotator =
                new JdbcPushTokenCiphertextRotator(dataSource, protector, keys);
        AtomicInteger totalRotated = new AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            java.util.List<Future<?>> futures = new java.util.ArrayList<>();
            for (int worker = 0; worker < 4; worker++) {
                futures.add(workers.submit(() -> {
                    int idlePasses = 0;
                    while (idlePasses < 100) {
                        var result = rotator.rotateBatch(3, false);
                        totalRotated.addAndGet(result.rotatedRows());
                        if (result.complete()) return;
                        if (result.rotatedRows() == 0) {
                            idlePasses++;
                            try {
                                Thread.sleep(10);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("rotation worker interrupted");
                            }
                        } else {
                            idlePasses = 0;
                        }
                    }
                    throw new IllegalStateException("rotation workers did not drain candidates");
                }));
            }
            for (Future<?> future : futures) future.get(30, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }

        assertEquals(24, totalRotated.get());
        assertEquals(0, rotator.rotateBatch(10, false).eligibleRowsRemaining());
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery(
                     "SELECT COUNT(*) FROM notification_push_device WHERE provider_token_key_id <> 'key-v2'")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
    }

    private PushDevice device(UUID tenant, UUID recipient, String token, int seconds) {
        return PushDevice.register(tenant, recipient, token, PushDevice.Platform.ANDROID,
                "rotation-test", Instant.parse("2026-10-28T02:00:00Z").plusSeconds(seconds));
    }

    private String ciphertext(UUID id) throws Exception {
        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement(
                     "SELECT provider_token_ciphertext FROM notification_push_device WHERE id = ?")) {
            statement.setObject(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private String keyId(UUID id) throws Exception {
        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement(
                     "SELECT provider_token_key_id FROM notification_push_device WHERE id = ?")) {
            statement.setObject(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getString(1);
            }
        }
    }

    private static SecretKey key(byte value) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, value);
        return new SecretKeySpec(bytes, "AES");
    }

    private static final class MutableKeys implements PushTokenKeyProvider {
        private final Map<String, SecretKey> available = new java.util.concurrent.ConcurrentHashMap<>();
        private volatile KeyMaterial active;

        private MutableKeys() {
            SecretKey first = key((byte) 1);
            SecretKey second = key((byte) 2);
            available.put("key-v1", first);
            available.put("key-v2", second);
            active = new KeyMaterial("key-v1", first);
        }

        void activate(String id) {
            active = new KeyMaterial(id, available.get(id));
        }

        void remove(String id) {
            available.remove(id);
        }

        @Override public KeyMaterial activeKey() { return active; }
        @Override public Optional<SecretKey> keyFor(String keyId) {
            return Optional.ofNullable(available.get(keyId));
        }
    }

    private static void executeMigration(DataSource dataSource) throws Exception {
        try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS notification_push_device CASCADE");
        }
        for (String resource : new String[]{
                "/db/migration/V2__notification_push_device.sql",
                "/db/migration/V4__notification_push_token_encryption.sql"}) {
            String sql;
            try (var stream = JdbcPushTokenCiphertextRotatorTest.class.getResourceAsStream(resource)) {
                if (stream == null) throw new IllegalStateException("Migration resource missing: " + resource);
                sql = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                for (String command : sql.split(";")) {
                    if (!command.isBlank()) statement.execute(command);
                }
            }
        }
    }
}
