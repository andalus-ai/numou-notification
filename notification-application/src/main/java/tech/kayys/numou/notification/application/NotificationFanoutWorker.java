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

/** Recoverable fan-out coordinator. It creates durable delivery jobs but never sends provider traffic. */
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
    private final Duration leaseDuration, initialRetryDelay, maxRetryDelay;
    private final int batchSize, maxAttempts;

    public NotificationFanoutWorker(NotificationFanoutRequestRepository requests, NotificationRepository notifications,
            NotificationDeliveryRouteResolver routeResolver, NotificationDeliveryEnqueuer enqueuer,
            Set<String> configuredProviderCodes, Clock clock, Duration leaseDuration,
            Duration initialRetryDelay, Duration maxRetryDelay, int batchSize, int maxAttempts) {
        this.requests = Objects.requireNonNull(requests, "requests is required");
        this.notifications = Objects.requireNonNull(notifications, "notifications is required");
        this.routeResolver = Objects.requireNonNull(routeResolver, "routeResolver is required");
        this.enqueuer = Objects.requireNonNull(enqueuer, "enqueuer is required");
        Objects.requireNonNull(configuredProviderCodes, "configuredProviderCodes is required");
        this.configuredProviderCodes = configuredProviderCodes.stream().map(code -> {
            Objects.requireNonNull(code, "provider code is required");
            String value = code.trim();
            if (value.isEmpty() || value.length() > NotificationFanoutRequest.MAX_PROVIDER_CODE_LENGTH)
                throw new IllegalArgumentException("invalid configured provider code");
            return value;
        }).collect(java.util.stream.Collectors.toUnmodifiableSet());
        this.clock = Objects.requireNonNull(clock, "clock is required");
        this.leaseDuration = positive(leaseDuration, "leaseDuration");
        this.initialRetryDelay = positive(initialRetryDelay, "initialRetryDelay");
        this.maxRetryDelay = positive(maxRetryDelay, "maxRetryDelay");
        if (maxRetryDelay.compareTo(initialRetryDelay) < 0)
            throw new IllegalArgumentException("maxRetryDelay must be >= initialRetryDelay");
        if (batchSize < 1 || batchSize > NotificationFanoutRequest.MAX_CLAIM_BATCH)
            throw new IllegalArgumentException("batchSize must be 1.." + NotificationFanoutRequest.MAX_CLAIM_BATCH);
        if (maxAttempts < 1 || maxAttempts > 100) throw new IllegalArgumentException("maxAttempts must be 1..100");
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
    }

    /** The host scheduler invokes this method explicitly; no implicit scheduler is installed. */
    public BatchResult processBatch() {
        Instant now = Instant.now(clock);
        UUID token = UUID.randomUUID();
        List<NotificationFanoutRequest> claimed = requests.claimDue(now, now.plus(leaseDuration), batchSize, token);
        int completed = 0, retrying = 0, dead = 0, leaseLost = 0;
        for (NotificationFanoutRequest request : claimed) {
            switch (process(request, token)) {
                case COMPLETED -> completed++;
                case RETRYING -> retrying++;
                case DEAD -> dead++;
                case LEASE_LOST -> leaseLost++;
            }
        }
        return new BatchResult(claimed.size(), completed, retrying, dead, leaseLost);
    }

    private Outcome process(NotificationFanoutRequest request, UUID token) {
        Notification notification = notifications.findById(request.tenantId(), request.recipientId(),
                request.notificationId()).orElse(null);
        if (notification == null) return dead(request, token, NOTIFICATION_MISSING);

        NotificationFanoutRequest snapshot = request;
        if (!request.routeResolved()) {
            NotificationDeliveryRouteResolver.Resolution resolution;
            try {
                resolution = Objects.requireNonNull(routeResolver.resolve(
                        new NotificationDeliveryRouteResolver.RouteRequest(request.tenantId(), request.recipientId(),
                                request.notificationId(), notification.type())), "route resolution is required");
            } catch (RuntimeException failure) {
                return retryOrDead(request, token, ROUTE_RESOLUTION_FAILED);
            }
            List<String> codes = resolution.routes().stream()
                    .map(NotificationDeliveryRouteResolver.Route::providerCode).toList();
            if (!configuredProviderCodes.containsAll(codes))
                return dead(request, token, PROVIDER_NOT_CONFIGURED);
            snapshot = requests.markResolved(request.tenantId(), request.id(), token,
                    resolution.policyVersion(), codes).orElse(null);
            if (snapshot == null) return Outcome.LEASE_LOST;
        } else if (!configuredProviderCodes.containsAll(request.resolvedProviderCodes())) {
            return dead(request, token, PROVIDER_NOT_CONFIGURED);
        }

        try {
            for (String provider : snapshot.resolvedProviderCodes()) enqueuer.enqueue(notification, provider);
        } catch (RuntimeException failure) {
            // The persisted route snapshot is reused on retry; delivery-job enqueue is idempotent.
            return retryOrDead(snapshot, token, JOB_ENQUEUE_FAILED);
        }
        return requests.markCompleted(snapshot.tenantId(), snapshot.id(), token, snapshot.policyVersion())
                .isPresent() ? Outcome.COMPLETED : Outcome.LEASE_LOST;
    }

    private Outcome retryOrDead(NotificationFanoutRequest request, UUID token, String code) {
        if (request.attemptCount() >= maxAttempts) return dead(request, token, code);
        long multiplier = 1L << Math.min(Math.max(request.attemptCount() - 1, 0), 30);
        long delay;
        try { delay = Math.multiplyExact(initialRetryDelay.toMillis(), multiplier); }
        catch (ArithmeticException overflow) { delay = maxRetryDelay.toMillis(); }
        Instant retryAt = Instant.now(clock).plusMillis(Math.min(delay, maxRetryDelay.toMillis()));
        return requests.scheduleRetry(request.tenantId(), request.id(), token, retryAt, code)
                .isPresent() ? Outcome.RETRYING : Outcome.LEASE_LOST;
    }

    private Outcome dead(NotificationFanoutRequest request, UUID token, String code) {
        return requests.markDead(request.tenantId(), request.id(), token, code).isPresent()
                ? Outcome.DEAD : Outcome.LEASE_LOST;
    }

    private static Duration positive(Duration value, String name) {
        Objects.requireNonNull(value, name + " is required");
        if (value.isZero() || value.isNegative() || value.toMillis() < 1)
            throw new IllegalArgumentException(name + " must be positive");
        return value;
    }

    private enum Outcome { COMPLETED, RETRYING, DEAD, LEASE_LOST }
    public record BatchResult(int claimed, int completed, int retrying, int dead, int leaseLost) {
        public BatchResult {
            if (claimed < 0 || completed < 0 || retrying < 0 || dead < 0 || leaseLost < 0
                    || completed + retrying + dead + leaseLost != claimed)
                throw new IllegalArgumentException("batch result counts must sum to claimed");
        }
    }
}
