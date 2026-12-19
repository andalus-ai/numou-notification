package tech.kayys.numou.notification.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.Cursor;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.DeadLetter;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.DeadLetterPage;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayCommand;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayResult;
import tech.kayys.numou.notification.application.port.NotificationOperationsContext;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class NotificationFanoutOperationsServiceTest {
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PRINCIPAL = UUID.randomUUID();
    private static final UUID REQUEST = UUID.randomUUID();
    private static final UUID OPERATION = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    @Test
    void readAndReplayRequireSeparateHostPermissions() {
        var repository = new RecordingRepository();
        var permissions = new java.util.HashSet<String>();
        var service = service(Optional.of(new NotificationOperationsContext.Operator(TENANT, PRINCIPAL)),
                (tenant, principal, permission) -> permissions.contains(permission), repository);

        assertThrows(NotificationFanoutOperationsService.ForbiddenNotificationOperationException.class,
                () -> service.listDeadLetters(null, 25));
        permissions.add(NotificationFanoutOperationsService.READ_PERMISSION);
        service.listDeadLetters(null, 25);
        assertThrows(NotificationFanoutOperationsService.ForbiddenNotificationOperationException.class,
                () -> service.replay(REQUEST, OPERATION, "operator requested retry"));
        permissions.add(NotificationFanoutOperationsService.REPLAY_PERMISSION);
        service.replay(REQUEST, OPERATION, "operator requested retry");

        assertEquals(TENANT, repository.lastReplay.get().tenantId());
        assertEquals(PRINCIPAL, repository.lastReplay.get().actorId());
    }

    @Test
    void missingVerifiedOperatorCannotReadOrReplay() {
        var service = service(Optional.empty(), (tenant, principal, permission) -> true, new RecordingRepository());
        assertThrows(NotificationFanoutOperationsService.UnauthenticatedNotificationOperatorException.class,
                () -> service.listDeadLetters(null, 25));
        assertThrows(NotificationFanoutOperationsService.UnauthenticatedNotificationOperatorException.class,
                () -> service.replay(REQUEST, OPERATION, "support requested"));
    }

    @Test
    void cursorIsBoundToVerifiedTenantAndPaginationIsBounded() {
        var repository = new RecordingRepository();
        var service = service(Optional.of(new NotificationOperationsContext.Operator(TENANT, PRINCIPAL)),
                (tenant, principal, permission) -> true, repository);
        var next = new Cursor(TENANT, NOW, UUID.randomUUID());
        String token = NotificationFanoutOperationsService.encodeCursor(next);
        service.listDeadLetters(token, 25);
        assertEquals(next, repository.lastCursor.get());

        UUID otherTenant = UUID.randomUUID();
        String foreignToken = NotificationFanoutOperationsService.encodeCursor(
                new Cursor(otherTenant, NOW, UUID.randomUUID()));
        assertThrows(IllegalArgumentException.class, () -> service.listDeadLetters(foreignToken, 25));
        assertThrows(IllegalArgumentException.class, () -> service.listDeadLetters(null, 101));
    }

    @Test
    void replayValidatesReasonAndUsesServerClock() {
        var repository = new RecordingRepository();
        var service = service(Optional.of(new NotificationOperationsContext.Operator(TENANT, PRINCIPAL)),
                (tenant, principal, permission) -> true, repository);
        assertThrows(IllegalArgumentException.class, () -> service.replay(REQUEST, OPERATION, "  "));
        assertThrows(IllegalArgumentException.class, () -> service.replay(REQUEST, OPERATION, "x".repeat(501)));
        service.replay(REQUEST, OPERATION, "  approved after investigation  ");
        assertEquals("approved after investigation", repository.lastReplay.get().reason());
        assertEquals(NOW, repository.lastReplay.get().occurredAt());
    }

    private static NotificationFanoutOperationsService service(
            Optional<NotificationOperationsContext.Operator> operator,
            tech.kayys.numou.notification.application.port.NotificationOperationsAuthorizer authorizer,
            RecordingRepository repository) {
        return new NotificationFanoutOperationsService(() -> operator, authorizer, repository,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static final class RecordingRepository implements NotificationFanoutOperationsRepository {
        private final AtomicReference<ReplayCommand> lastReplay = new AtomicReference<>();
        private final AtomicReference<Cursor> lastCursor = new AtomicReference<>();

        @Override
        public DeadLetterPage listDeadLetters(UUID tenantId, Cursor cursor, int limit) {
            lastCursor.set(cursor);
            var rows = java.util.stream.IntStream.range(0, Math.min(limit, 1))
                    .mapToObj(i -> new DeadLetter(REQUEST, REQUEST, "DEAD", 3, NOW, NOW,
                            "provider_unavailable", true, "policy-v1", List.of("FCM"))).toList();
            return new DeadLetterPage(rows, null);
        }

        @Override
        public ReplayResult replay(ReplayCommand command) {
            lastReplay.set(command);
            return new ReplayResult(command.requestId(), command.operationId(), false);
        }
    }
}
