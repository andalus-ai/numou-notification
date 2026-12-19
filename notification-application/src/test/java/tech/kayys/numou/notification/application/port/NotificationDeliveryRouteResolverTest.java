package tech.kayys.numou.notification.application.port;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NotificationDeliveryRouteResolverTest {
    @Test
    void acceptsExplicitNoRouteDecision() {
        var result = NotificationDeliveryRouteResolver.Resolution.noEligibleRoute("tenant-policy-v3");
        assertEquals("tenant-policy-v3", result.policyVersion());
        assertTrue(result.routes().isEmpty());
    }

    @Test
    void preservesDeterministicPriorityAndProviderOrdering() {
        var result = new NotificationDeliveryRouteResolver.Resolution("policy-7", List.of(
                new NotificationDeliveryRouteResolver.Route("APNS", 10),
                new NotificationDeliveryRouteResolver.Route("FCM", 10),
                new NotificationDeliveryRouteResolver.Route("WEB_PUSH", 20)));
        assertEquals(List.of("APNS", "FCM", "WEB_PUSH"),
                result.routes().stream().map(NotificationDeliveryRouteResolver.Route::providerCode).toList());
    }

    @Test
    void rejectsDuplicateProviderRoutes() {
        assertThrows(IllegalArgumentException.class, () ->
                new NotificationDeliveryRouteResolver.Resolution("policy-1", List.of(
                        new NotificationDeliveryRouteResolver.Route("FCM", 1),
                        new NotificationDeliveryRouteResolver.Route("FCM", 2))));
    }

    @Test
    void rejectsNonDeterministicRouteOrder() {
        assertThrows(IllegalArgumentException.class, () ->
                new NotificationDeliveryRouteResolver.Resolution("policy-1", List.of(
                        new NotificationDeliveryRouteResolver.Route("WEB_PUSH", 2),
                        new NotificationDeliveryRouteResolver.Route("FCM", 1))));
    }

    @Test
    void rejectsTooManyRoutesAndInvalidRequestScope() {
        var routes = java.util.stream.IntStream.range(0, 17)
                .mapToObj(i -> new NotificationDeliveryRouteResolver.Route("provider-" + i, i))
                .toList();
        assertThrows(IllegalArgumentException.class,
                () -> new NotificationDeliveryRouteResolver.Resolution("policy-1", routes));
        assertThrows(NullPointerException.class, () ->
                new NotificationDeliveryRouteResolver.RouteRequest(null, UUID.randomUUID(),
                        UUID.randomUUID(), "task.assigned"));
    }
}
