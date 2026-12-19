package tech.kayys.numou.notification.application.port;

import java.util.List;
import java.util.Objects;

/**
 * Host-owned, deterministic selection of delivery providers for a persisted
 * notification. Implementations apply tenant and recipient policy; the
 * application must never infer a provider from adapter registration order.
 *
 * <p>A resolver outage should be surfaced as an exception so the fan-out
 * coordinator can retry it. Returning {@link Resolution#noEligibleRoute}
 * means policy was evaluated successfully and intentionally selected none.
 */
@FunctionalInterface
public interface NotificationDeliveryRouteResolver {
    int MAX_ROUTES = 16;
    int MAX_PROVIDER_CODE_LENGTH = 40;
    int MAX_POLICY_VERSION_LENGTH = 120;

    Resolution resolve(RouteRequest request);

    record RouteRequest(java.util.UUID tenantId, java.util.UUID recipientId,
                        java.util.UUID notificationId, String notificationType) {
        public RouteRequest {
            Objects.requireNonNull(tenantId, "tenantId is required");
            Objects.requireNonNull(recipientId, "recipientId is required");
            Objects.requireNonNull(notificationId, "notificationId is required");
            notificationType = required(notificationType, "notificationType", 120);
        }
    }

    /** Provider affinity plus an explicit ordering supplied by host policy. */
    record Route(String providerCode, int priority) {
        public Route {
            providerCode = required(providerCode, "providerCode", MAX_PROVIDER_CODE_LENGTH);
            if (priority < 0) throw new IllegalArgumentException("priority cannot be negative");
        }
    }

    /**
     * A successfully evaluated policy snapshot. Empty routes are an explicit
     * no-delivery decision, never a signal to choose a default provider.
     */
    record Resolution(String policyVersion, List<Route> routes) {
        public Resolution {
            policyVersion = required(policyVersion, "policyVersion", MAX_POLICY_VERSION_LENGTH);
            Objects.requireNonNull(routes, "routes is required");
            if (routes.size() > MAX_ROUTES) {
                throw new IllegalArgumentException("routes cannot exceed " + MAX_ROUTES);
            }
            routes = List.copyOf(routes);
            java.util.Set<String> providers = new java.util.HashSet<>();
            Route previous = null;
            for (Route route : routes) {
                Objects.requireNonNull(route, "route is required");
                if (!providers.add(route.providerCode())) {
                    throw new IllegalArgumentException("duplicate provider route: " + route.providerCode());
                }
                if (previous != null && ROUTE_ORDER.compare(previous, route) > 0) {
                    throw new IllegalArgumentException("routes must be ordered by priority then providerCode");
                }
                previous = route;
            }
        }

        public static Resolution noEligibleRoute(String policyVersion) {
            return new Resolution(policyVersion, List.of());
        }
    }

    java.util.Comparator<Route> ROUTE_ORDER =
            java.util.Comparator.comparingInt(Route::priority).thenComparing(Route::providerCode);

    private static String required(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field + " is required");
        String normalized = value.trim();
        if (normalized.isEmpty() || normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " must contain 1.." + maxLength + " characters");
        }
        return normalized;
    }
}
