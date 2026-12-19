package tech.kayys.numou.notification.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Tenant-scoped operator persistence. Replay and its audit row are one atomic operation. */
public interface NotificationFanoutOperationsRepository {
    DeadLetterPage listDeadLetters(UUID tenantId, Cursor cursor, int limit);

    ReplayResult replay(ReplayCommand command);

    record Cursor(Instant createdAt, UUID id) {
        public Cursor {
            Objects.requireNonNull(createdAt, "createdAt is required");
            Objects.requireNonNull(id, "id is required");
        }
    }

    record DeadLetter(
            UUID id,
            UUID notificationId,
            String status,
            int attemptCount,
            Instant createdAt,
            Instant nextAttemptAt,
            String failureCode,
            boolean routeResolved,
            String policyVersion,
            List<String> providerCodes) {
        public DeadLetter {
            Objects.requireNonNull(id, "id is required");
            Objects.requireNonNull(notificationId, "notificationId is required");
            Objects.requireNonNull(status, "status is required");
            Objects.requireNonNull(createdAt, "createdAt is required");
            Objects.requireNonNull(nextAttemptAt, "nextAttemptAt is required");
            failureCode = failureCode == null ? "" : failureCode;
            policyVersion = policyVersion == null ? "" : policyVersion;
            providerCodes = List.copyOf(Objects.requireNonNull(providerCodes, "providerCodes is required"));
            if (attemptCount < 0) throw new IllegalArgumentException("attemptCount cannot be negative");
            if (!"DEAD".equals(status)) throw new IllegalArgumentException("dead-letter view must contain DEAD requests only");
        }
    }

    record DeadLetterPage(List<DeadLetter> items, Cursor nextCursor) {
        public DeadLetterPage {
            items = List.copyOf(Objects.requireNonNull(items, "items is required"));
        }
    }

    record ReplayCommand(
            UUID tenantId,
            UUID requestId,
            UUID operationId,
            UUID actorId,
            String reason,
            Instant occurredAt) {
        public ReplayCommand {
            Objects.requireNonNull(tenantId, "tenantId is required");
            Objects.requireNonNull(requestId, "requestId is required");
            Objects.requireNonNull(operationId, "operationId is required");
            Objects.requireNonNull(actorId, "actorId is required");
            Objects.requireNonNull(reason, "reason is required");
            Objects.requireNonNull(occurredAt, "occurredAt is required");
        }
    }

    record ReplayResult(UUID requestId, UUID operationId, boolean alreadyApplied) {
        public ReplayResult {
            Objects.requireNonNull(requestId, "requestId is required");
            Objects.requireNonNull(operationId, "operationId is required");
        }
    }
}
