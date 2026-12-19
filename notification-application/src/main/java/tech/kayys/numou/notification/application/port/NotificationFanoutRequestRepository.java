package tech.kayys.numou.notification.application.port;

import tech.kayys.numou.notification.domain.NotificationFanoutRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable work-queue contract; all transitions are tenant- and lease-token-fenced. */
public interface NotificationFanoutRequestRepository {
    List<NotificationFanoutRequest> claimDue(Instant now, Instant leaseExpiry, int limit, UUID leaseToken);

    /** Persist the exact route snapshot before any provider jobs are materialized. */
    Optional<NotificationFanoutRequest> markResolved(UUID tenantId, UUID requestId, UUID leaseToken,
            String policyVersion, List<String> providerCodes);

    Optional<NotificationFanoutRequest> markCompleted(UUID tenantId, UUID requestId,
            UUID leaseToken, String policyVersion);
    Optional<NotificationFanoutRequest> scheduleRetry(UUID tenantId, UUID requestId,
            UUID leaseToken, Instant retryAt, String safeFailureCode);
    Optional<NotificationFanoutRequest> markDead(UUID tenantId, UUID requestId,
            UUID leaseToken, String safeFailureCode);
}
