package tech.kayys.numou.notification.domain;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable, tenant-scoped work item that materializes provider-specific delivery jobs. */
public record NotificationFanoutRequest(
        UUID id, UUID tenantId, UUID recipientId, UUID notificationId,
        Status status, int attemptCount, Instant createdAt, Instant nextAttemptAt,
        UUID leaseToken, Instant leaseUntil, String policyVersion,
        List<String> resolvedProviderCodes, boolean routeResolved, String lastFailureCode) {

    public static final int MAX_FAILURE_CODE_LENGTH = 120;
    public static final int MAX_POLICY_VERSION_LENGTH = 120;
    public static final int MAX_PROVIDER_CODE_LENGTH = 40;
    public static final int MAX_CLAIM_BATCH = 100;
    public static final int MAX_ROUTES = 16;

    public enum Status { PENDING, IN_FLIGHT, RETRY_WAIT, COMPLETED, DEAD }

    public NotificationFanoutRequest {
        Objects.requireNonNull(id, "id is required");
        Objects.requireNonNull(tenantId, "tenantId is required");
        Objects.requireNonNull(recipientId, "recipientId is required");
        Objects.requireNonNull(notificationId, "notificationId is required");
        Objects.requireNonNull(status, "status is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
        Objects.requireNonNull(nextAttemptAt, "nextAttemptAt is required");
        if (attemptCount < 0) throw new IllegalArgumentException("attemptCount cannot be negative");
        if (nextAttemptAt.isBefore(createdAt)) throw new IllegalArgumentException("nextAttemptAt precedes creation");
        if (status == Status.IN_FLIGHT) {
            Objects.requireNonNull(leaseToken, "in-flight request requires leaseToken");
            Objects.requireNonNull(leaseUntil, "in-flight request requires leaseUntil");
            if (!leaseUntil.isAfter(createdAt)) throw new IllegalArgumentException("leaseUntil must follow creation");
        } else if (leaseToken != null || leaseUntil != null) {
            throw new IllegalArgumentException("non in-flight request cannot retain a lease");
        }
        policyVersion = boundedOptional(policyVersion, MAX_POLICY_VERSION_LENGTH, "policyVersion");
        lastFailureCode = boundedOptional(lastFailureCode, MAX_FAILURE_CODE_LENGTH, "lastFailureCode");
        Objects.requireNonNull(resolvedProviderCodes, "resolvedProviderCodes is required");
        resolvedProviderCodes = List.copyOf(resolvedProviderCodes);
        if (resolvedProviderCodes.size() > MAX_ROUTES) throw new IllegalArgumentException("too many resolved routes");
        HashSet<String> unique = new HashSet<>();
        for (String code : resolvedProviderCodes) {
            String normalized = boundedRequired(code, MAX_PROVIDER_CODE_LENGTH, "providerCode");
            if (!unique.add(normalized)) throw new IllegalArgumentException("duplicate resolved provider code");
        }
        if (routeResolved && policyVersion.isEmpty())
            throw new IllegalArgumentException("resolved route snapshot requires policyVersion");
        if (!routeResolved && (!policyVersion.isEmpty() || !resolvedProviderCodes.isEmpty()))
            throw new IllegalArgumentException("unresolved request cannot contain a route snapshot");
    }

    public static NotificationFanoutRequest pending(UUID tenantId, UUID recipientId,
                                                       UUID notificationId, Instant now) {
        return new NotificationFanoutRequest(notificationId, tenantId, recipientId, notificationId,
                Status.PENDING, 0, now, now, null, null, "", List.of(), false, "");
    }

    private static String boundedOptional(String value, int max, String field) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.length() > max) throw new IllegalArgumentException(field + " exceeds " + max);
        return normalized;
    }

    private static String boundedRequired(String value, int max, String field) {
        Objects.requireNonNull(value, field + " is required");
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > max)
            throw new IllegalArgumentException(field + " must contain 1.." + max + " characters");
        return normalized;
    }
}
