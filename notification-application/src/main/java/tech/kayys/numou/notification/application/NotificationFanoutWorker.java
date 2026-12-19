package tech.kayys.numou.notification.application;

import tech.kayys.numou.notification.application.port.NotificationDeliveryRouteResolver;
import tech.kayys.numou.notification.application.port.NotificationFanoutRequestRepository;
import tech.kayys.numou.notification.application.port.NotificationRepository;
import tech.kayys.numou.notification.domain.Notification;
import tech.kayys.numou.notification.domain.NotificationFanoutRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Recoverable fan-out coordinator. It materializes provider-specific jobs through
 * the existing enqueuer; it never sends provider traffic or writes delivery rows.
 *
 * <p>The host must supply an explicit route resolver and the configured provider
 * codes. There is intentionally no default route or adapter-discovery fallback.
 */
public final class NotificationFanoutWorker {
    private static final String NOTIFICATION_MISSING = "notification_missing";
    private static final String ROUTE_RESOLUTION_FAILED = "route_resolution_failed";
    private static final String PROVIDER_NOT_CONFIGURED = "route_provider_unavailable";
    private static final String JOB_ENQUEUE_FAILED = "delivery_job_enqueue_failed";

    private final NotificationFanoutRequestRepository requests;
    private final NotificationRepository notifications;
    private final NotificationDeliveryRouteResolver routeResolver;
    private final NotificationDeliveryEnqueuer enqueuer;
    private final Set<String> configuredProviderCodes;
    private final Clock clock;
    private final Duration leaseDuration;
    private final Duration initialRetryDelay;
    private final Duration maxRetryDelay;
    private final int batchSize;
    private final int maxAttempts;

    public NotificationFanoutWorker(
            NotificationFanoutRequestRepository requests,
            NotificationRepository notifications,
            NotificationDeliveryRouteResolver routeResolver,
            NotificationDeliveryEnqueuer enqueuer,
            Set<String> configuredProviderCodes,
            Clock clock,
            Duration leaseDuration,
            Duration initialRetryDelay,
            Duration maxRetryDelay,
            int batchSize,
            int maxAttempts) {
        this.requests = Objects.requireNonNull(requests, "requests is required");
        this.notifications = Objects.requireNonNull(notifications, "notifications is required");
        this.routeResolver = Objects.requireNonNull(routeResolver, "routeResolver is required");
        this.enqueuer = Objects.requireNonNull(enqueuer, "enqueuer is required");
        Objects.requireNonNull(configuredProviderCodes, "configuredProviderCodes is required");
        Set<String> normalized = configuredProviderCodes.stream().map(code -> {
            Objects.requireNonNull(code, "provider code is required");
            String value = code.trim();
            if (value.isEmpty() || value.length() > 40)
                throw new IllegalArgumentException("provider code must contain 1..40 characters");
            return value;
        }).collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.configuredProviderCodes = normalized;
        this.clock = Objects.requireNonNull(clock, "clock is required");
        this.leaseDuration = positive(leaseDuration, "leaseDuration");
        this.initialRetryDelay = positive(initialRetryDelay, "initialRetryDelay");
        this.maxRetryDelay = positive(maxRetryDelay, "maxRetryDelay");
        if (maxRetryDelay.compareTo(initialRetryDelay) < 0)
            throw new IllegalArgumentException("maxRetryDelay must be >= initialRetryDelay");
        if (batchSize < 1 || batchSize > NotificationFanoutRequest.MAX_CLAIM_BATCH)
            throw new IllegalArgumentException("batchSize must be 1.." + NotificationFanoutRequest.MAX_CLAIM_BATCH);
        if (maxAttempts < 1 || maxAttempts > 100)
            throw new IllegalArgumentException("maxAttempts must be 1..100");
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
    }

    /** Called by an explicit host scheduler; no implicit scheduler is installed by this capability. */
    public BatchResult processBatch() {
        Instant startedAt = Instant.now(clock);
        UUID leaseToken = UUID.randomUUID();
        List<NotificationFanoutRequest> claimed =
                requests.claimDue(startedAt, startedAt.plus(leaseDuration), batchSize, leaseToken);
        int completed = 0, retrying = 0, dead = 0, leaseLost = 0;
        for (NotificationFanoutRequest request : claimed) {
            Outcome outcome = process(request, leaseToken);
            switch (outcome) {
                case COMPLETED -> completed++;
                case RETRYING -> retrying++;
                case DEAD -> dead++;
                case LEASE_LOST -> leaseLost++;
            }
        }
        return new BatchResult(claimed.size(), completed, retrying, dead, leaseLost);
    }

    private Outcome process(NotificationFanoutRequest request, UUID leaseToken) {
        Notification notification = notifications.findById(
                request.tenantId(), request.recipientId(), request.notificationId()).orElse(null);
        if (notification == null) return dead(request, leaseToken, NOTIFICATION_MISSING);

        NotificationDeliveryRouteResolver.Resolution resolution;
        try {
            resolution = Objects.requireNonNull(routeResolver.resolve(
                    new NotificationDeliveryRouteResolver.RouteRequest(
                            request.tenantId(), request.recipientId(), request.notificationId(), notification.type())),
                    "route resolution is required");
        } catch (RuntimeException failure) {
            return retryOrDead(request, leaseToken, ROUTE_RESOLUTION_FAILED);
        }

        // Validate the entire policy result before enqueuing any provider jobs.
        // A partially configured host must not silently route only a subset.
        boolean allConfigured = resolution.routes().stream()
                .allMatch(route -> configuredProviderCodes.contains(route.providerCode()));
        if (!allConfigured) return dead(request, leaseToken, PROVIDER_NOT_CONFIGURED);

        try {
            for (NotificationDeliveryRouteResolver.Route route : resolution.routes()) {
                enqueuer.enqueue(notification, route.providerCode());
            }
        } catch (RuntimeException failure) {
            // Enqueue is idempotent by notification/device/provider. A retry safely
            // resumes after partial progress without duplicating logical jobs.
            return retryOrDead(request, leaseToken, JOB_ENQUEUE_FAILED);
        }

        return requests.markCompleted(request.tenantId(), request.id(), leaseToken, resolution.policyVersion())
                .isPresent() ? Outcome.COMPLETED : Outcome.LEASE_LOST;
    }

    private Outcome retryOrDead(NotificationFanoutRequest request, UUID leaseToken, String safeCode) {
        if (request.attemptCount() >= maxAttempts) return dead(request, leaseToken, safeCode);
        Instant retryAt = Instant.now(clock).plus(retryDelay(request.attemptCount()));
        return requests.scheduleRetry(request.tenantId(), request.id(), leaseToken, retryAt, safeCode)
                .isPresent() ? Outcome.RETRYING : Outcome.LEASE_LOST;
    }

    private Outcome dead(NotificationFanoutRequest request, UUID leaseToken, String safeCode) {
        return requests.markDead(request.tenantId(), request.id(), leaseToken, safeCode)
                .isPresent() ? Outcome.DEAD : Outcome.LEASE_LOST;
    }

    private Duration retryDelay(int attemptCount) {
        long multiplier = 1L << Math.min(Math.max(attemptCount - 1, 0), 30);
        long initial;
        try {
            initial = Math.multiplyExact(initialRetryDelay.toMillis(), multiplier);
        } catch (ArithmeticException overflow) {
            return maxRetryDelay;
        }
        return Duration.ofMillis(Math.min(initial, maxRetryDelay.toMillis()));
    }

    private static Duration positive(Duration value, String field) {
        Objects.requireNonNull(value, field + " is required");
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(field + " must be positive");
        if (value.toMillis() < 1) throw new IllegalArgumentException(field + " must be at least 1 millisecond");
        return value;
    }

    private enum Outcome { COMPLETED, RETRYING, DEAD, LEASE_LOST }

    public record BatchResult(int claimed, int completed, int retrying, int dead, int leaseLost) {
        public BatchResult {
            if (claimed < 0 || completed < 0 || retrying < 0 || dead < 0 || leaseLost < 0
                    || completed + retrying + dead + leaseLost != claimed) {
                throw new IllegalArgumentException("batch result counts must be non-negative and sum to claimed");
            }
        }
    }
}
