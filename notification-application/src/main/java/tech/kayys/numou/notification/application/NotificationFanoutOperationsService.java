package tech.kayys.numou.notification.application;

import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.Cursor;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.DeadLetterPage;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayCommand;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository.ReplayResult;
import tech.kayys.numou.notification.application.port.NotificationOperationsAuthorizer;
import tech.kayys.numou.notification.application.port.NotificationOperationsContext;

import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/** Host-authorized dead-letter inspection and explicit replay use cases. */
public final class NotificationFanoutOperationsService {
    public static final String READ_PERMISSION = "notification.fanout.dead-letter.read";
    public static final String REPLAY_PERMISSION = "notification.fanout.dead-letter.replay";
    public static final int DEFAULT_PAGE_SIZE = 25;
    public static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_REASON_LENGTH = 500;
    private final NotificationOperationsContext context;
    private final NotificationOperationsAuthorizer authorizer;
    private final NotificationFanoutOperationsRepository repository;
    private final Clock clock;

    public NotificationFanoutOperationsService(NotificationOperationsContext context,
            NotificationOperationsAuthorizer authorizer, NotificationFanoutOperationsRepository repository, Clock clock) {
        this.context = Objects.requireNonNull(context, "context is required");
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer is required");
        this.repository = Objects.requireNonNull(repository, "repository is required");
        this.clock = Objects.requireNonNull(clock, "clock is required");
    }

    public DeadLetterPage listDeadLetters(String cursorToken, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE_SIZE);
        var operator = requireOperator();
        requirePermission(operator.tenantId(), operator.principalId(), READ_PERMISSION);
        Cursor cursor = decodeCursor(cursorToken, operator.tenantId());
        DeadLetterPage page = repository.listDeadLetters(operator.tenantId(), cursor, limit + 1);
        if (page.items().size() <= limit) return page;
        var visible = page.items().subList(0, limit);
        var last = visible.getLast();
        return new DeadLetterPage(visible, new Cursor(operator.tenantId(), last.createdAt(), last.id()));
    }

    public ReplayResult replay(UUID requestId, UUID operationId, String reason) {
        Objects.requireNonNull(requestId, "requestId is required");
        Objects.requireNonNull(operationId, "operationId is required");
        String normalizedReason = Objects.requireNonNull(reason, "reason is required").trim();
        if (normalizedReason.isEmpty() || normalizedReason.length() > MAX_REASON_LENGTH)
            throw new IllegalArgumentException("reason must contain 1.." + MAX_REASON_LENGTH + " characters");
        var operator = requireOperator();
        requirePermission(operator.tenantId(), operator.principalId(), REPLAY_PERMISSION);
        return repository.replay(new ReplayCommand(operator.tenantId(), requestId, operationId,
                operator.principalId(), normalizedReason, Instant.now(clock)));
    }

    private NotificationOperationsContext.Operator requireOperator() {
        return context.currentOperator().orElseThrow(UnauthenticatedNotificationOperatorException::new);
    }
    private void requirePermission(UUID tenantId, UUID principalId, String permission) {
        if (!authorizer.isAllowed(tenantId, principalId, permission)) throw new ForbiddenNotificationOperationException();
    }
    private static Cursor decodeCursor(String token, UUID tenantId) {
        if (token == null || token.isBlank()) return null;
        if (token.length() > 512) throw new IllegalArgumentException("cursor is invalid");
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(token), java.nio.charset.StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|", -1);
            if (parts.length != 3) throw new IllegalArgumentException("cursor is invalid");
            UUID cursorTenant = UUID.fromString(parts[0]);
            if (!tenantId.equals(cursorTenant)) throw new IllegalArgumentException("cursor is invalid");
            return new Cursor(cursorTenant, Instant.parse(parts[1]), UUID.fromString(parts[2]));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("cursor is invalid", invalid);
        }
    }
    public static String encodeCursor(Cursor cursor) {
        Objects.requireNonNull(cursor, "cursor is required");
        String value = cursor.tenantId() + "|" + cursor.createdAt() + "|" + cursor.id();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static final class UnauthenticatedNotificationOperatorException extends RuntimeException {
        public UnauthenticatedNotificationOperatorException() { super("A verified notification operator is required"); }
    }
    public static final class ForbiddenNotificationOperationException extends RuntimeException {
        public ForbiddenNotificationOperationException() { super("Notification operator permission is required"); }
    }
    public static final class NotificationFanoutNotFoundException extends RuntimeException {
        public NotificationFanoutNotFoundException() { super("Notification fan-out request was not found"); }
    }
    public static final class NotificationReplayIdempotencyConflictException extends RuntimeException {
        public NotificationReplayIdempotencyConflictException() { super("Replay operation ID is already used for another command"); }
    }
}
