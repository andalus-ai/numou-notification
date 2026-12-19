package tech.kayys.numou.notification.application;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.notification.application.port.*;
import tech.kayys.numou.notification.domain.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class NotificationFanoutWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void enqueuesJobsForEveryExplicitConfiguredRouteAndCompletes() {
        Fixture f = new Fixture();
        var result = f.worker(request -> new NotificationDeliveryRouteResolver.Resolution("tenant-policy-v4", List.of(
                new NotificationDeliveryRouteResolver.Route("FCM", 1),
                new NotificationDeliveryRouteResolver.Route("APNS", 2))), Set.of("FCM", "APNS")).processBatch();

        assertEquals(new NotificationFanoutWorker.BatchResult(1, 1, 0, 0, 0), result);
        assertEquals(Set.of("FCM", "APNS"), f.jobs.stored.stream().map(NotificationDeliveryJob::provider).collect(java.util.stream.Collectors.toSet()));
        assertEquals(NotificationFanoutRequest.Status.COMPLETED, f.requests.current.status());
        assertEquals("tenant-policy-v4", f.requests.current.policyVersion());
    }

    @Test
    void explicitEmptyRouteSetCompletesWithoutInventingProvider() {
        Fixture f = new Fixture();
        var result = f.worker(request -> NotificationDeliveryRouteResolver.Resolution.noEligibleRoute("policy-no-channels"),
                Set.of("FCM")).processBatch();

        assertEquals(1, result.completed());
        assertTrue(f.jobs.stored.isEmpty());
        assertEquals(NotificationFanoutRequest.Status.COMPLETED, f.requests.current.status());
    }

    @Test
    void resolverFailureSchedulesSafeRetryAndDoesNotCreateJobs() {
        Fixture f = new Fixture();
        var result = f.worker(request -> { throw new IllegalStateException("secret provider/policy details"); },
                Set.of("FCM")).processBatch();

        assertEquals(1, result.retrying());
        assertEquals("route_resolution_failed", f.requests.current.lastFailureCode());
        assertTrue(f.jobs.stored.isEmpty());
    }

    @Test
    void unknownProviderRouteFailsClosedBeforeAnyJobIsCreated() {
        Fixture f = new Fixture();
        var result = f.worker(request -> new NotificationDeliveryRouteResolver.Resolution("policy-v1", List.of(
                new NotificationDeliveryRouteResolver.Route("UNCONFIGURED", 1))),
                Set.of("FCM")).processBatch();

        assertEquals(1, result.dead());
        assertEquals("route_provider_unavailable", f.requests.current.lastFailureCode());
        assertTrue(f.jobs.stored.isEmpty());
    }

    @Test
    void partialEnqueueFailureIsRetryableAndExistingJobsRemainIdempotent() {
        Fixture f = new Fixture();
        f.jobs.failOnceForProvider = "APNS";
        var resolver = (NotificationDeliveryRouteResolver) request ->
                new NotificationDeliveryRouteResolver.Resolution("policy-v1", List.of(
                        new NotificationDeliveryRouteResolver.Route("FCM", 1),
                        new NotificationDeliveryRouteResolver.Route("APNS", 2)));
        var first = f.worker(resolver, Set.of("FCM", "APNS")).processBatch();

        assertEquals(1, first.retrying());
        assertEquals(1, f.jobs.stored.size());
        assertEquals("delivery_job_enqueue_failed", f.requests.current.lastFailureCode());
    }

    private static final class Fixture {
        final UUID tenant = UUID.randomUUID();
        final UUID recipient = UUID.randomUUID();
        final Notification notification = Notification.create(tenant, recipient, "task.assigned",
                "Task assigned", "Details", "task:1", "task-assigned-1", NOW);
        final PushDevice device = PushDevice.register(tenant, recipient, "test-token",
                PushDevice.Platform.ANDROID, "test-app", NOW);
        final MemoryRequests requests = new MemoryRequests(NotificationFanoutRequest.pending(
                tenant, recipient, notification.id(), NOW));
        final MemoryJobs jobs = new MemoryJobs();
        final NotificationRepository notifications = new NotificationRepository() {
            public Notification createIfAbsent(Notification value) { return value; }
            public List<Notification> findInbox(UUID t, UUID r, int limit, Instant before) { return List.of(); }
            public Optional<Notification> findById(UUID t, UUID r, UUID id) {
                return tenant.equals(t) && recipient.equals(r) && notification.id().equals(id)
                        ? Optional.of(notification) : Optional.empty();
            }
            public Optional<Notification> markRead(UUID t, UUID r, UUID id, Instant at) { return Optional.empty(); }
        };

        NotificationFanoutWorker worker(NotificationDeliveryRouteResolver resolver, Set<String> providers) {
            var devices = new PushDeviceRepository() {
                public PushDevice registerOrRefresh(PushDevice value) { return value; }
                public List<PushDevice> findActiveByRecipient(UUID t, UUID r) {
                    return tenant.equals(t) && recipient.equals(r) ? List.of(device) : List.of();
                }
                public Optional<PushDevice> disable(UUID t, UUID r, UUID id, Instant at) { return Optional.empty(); }
            };
            var enqueuer = new NotificationDeliveryEnqueuer(devices, jobs, Clock.fixed(NOW, ZoneOffset.UTC));
            return new NotificationFanoutWorker(requests, notifications, resolver, enqueuer, providers,
                    Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(30), Duration.ofSeconds(10),
                    Duration.ofMinutes(5), 10, 4);
        }
    }

    private static final class MemoryJobs implements NotificationDeliveryJobRepository {
        final List<NotificationDeliveryJob> stored = new ArrayList<>();
        String failOnceForProvider;
        public NotificationDeliveryJob enqueue(NotificationDeliveryJob job) {
            if (job.provider().equals(failOnceForProvider)) {
                failOnceForProvider = null;
                throw new IllegalStateException("simulated enqueue outage");
            }
            return stored.stream().filter(old -> old.tenantId().equals(job.tenantId())
                    && old.idempotencyKey().equals(job.idempotencyKey())).findFirst()
                    .orElseGet(() -> { stored.add(job); return job; });
        }
        public List<NotificationDeliveryJob> claimDue(Instant now, Instant expiry, int limit, UUID token) { return List.of(); }
        public Optional<NotificationDeliveryJob> markDelivered(UUID t, UUID id, UUID token, Instant now) { return Optional.empty(); }
        public Optional<NotificationDeliveryJob> scheduleRetry(UUID t, UUID id, UUID token, Instant at, String code) { return Optional.empty(); }
        public Optional<NotificationDeliveryJob> markDead(UUID t, UUID id, UUID token, String code) { return Optional.empty(); }
        public Optional<NotificationDeliveryJob> markSuppressed(UUID t, UUID id, UUID token, String code) { return Optional.empty(); }
    }

    private static final class MemoryRequests implements NotificationFanoutRequestRepository {
        NotificationFanoutRequest current;
        MemoryRequests(NotificationFanoutRequest request) { current = request; }
        public List<NotificationFanoutRequest> claimDue(Instant now, Instant expiry, int limit, UUID token) {
            if (current.status() != NotificationFanoutRequest.Status.PENDING
                    && !(current.status() == NotificationFanoutRequest.Status.RETRY_WAIT && !current.nextAttemptAt().isAfter(now)))
                return List.of();
            current = new NotificationFanoutRequest(current.id(), current.tenantId(), current.recipientId(),
                    current.notificationId(), NotificationFanoutRequest.Status.IN_FLIGHT, current.attemptCount() + 1,
                    current.createdAt(), current.nextAttemptAt(), token, expiry, current.policyVersion(), current.lastFailureCode());
            return List.of(current);
        }
        public Optional<NotificationFanoutRequest> markCompleted(UUID tenant, UUID id, UUID token, String version) {
            if (!owns(tenant, id, token)) return Optional.empty();
            current = new NotificationFanoutRequest(current.id(), current.tenantId(), current.recipientId(),
                    current.notificationId(), NotificationFanoutRequest.Status.COMPLETED, current.attemptCount(),
                    current.createdAt(), current.nextAttemptAt(), null, null, version, "");
            return Optional.of(current);
        }
        public Optional<NotificationFanoutRequest> scheduleRetry(UUID tenant, UUID id, UUID token, Instant at, String code) {
            if (!owns(tenant, id, token)) return Optional.empty();
            current = new NotificationFanoutRequest(current.id(), current.tenantId(), current.recipientId(),
                    current.notificationId(), NotificationFanoutRequest.Status.RETRY_WAIT, current.attemptCount(),
                    current.createdAt(), at, null, null, current.policyVersion(), code);
            return Optional.of(current);
        }
        public Optional<NotificationFanoutRequest> markDead(UUID tenant, UUID id, UUID token, String code) {
            if (!owns(tenant, id, token)) return Optional.empty();
            current = new NotificationFanoutRequest(current.id(), current.tenantId(), current.recipientId(),
                    current.notificationId(), NotificationFanoutRequest.Status.DEAD, current.attemptCount(),
                    current.createdAt(), current.nextAttemptAt(), null, null, current.policyVersion(), code);
            return Optional.of(current);
        }
        private boolean owns(UUID tenant, UUID id, UUID token) {
            return current.tenantId().equals(tenant) && current.id().equals(id)
                    && current.status() == NotificationFanoutRequest.Status.IN_FLIGHT
                    && current.leaseToken().equals(token);
        }
    }
}
