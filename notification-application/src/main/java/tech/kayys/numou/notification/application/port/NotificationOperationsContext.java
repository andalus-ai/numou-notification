package tech.kayys.numou.notification.application.port;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Host-supplied, verified operator identity; intentionally separate from recipient request context. */
public interface NotificationOperationsContext {
    Optional<Operator> currentOperator();

    record Operator(UUID tenantId, UUID principalId) {
        public Operator {
            Objects.requireNonNull(tenantId, "tenantId is required");
            Objects.requireNonNull(principalId, "principalId is required");
        }
    }
}
