package tech.kayys.numou.notification.adapter.security;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tech.kayys.numou.notification.application.port.NotificationOperationsContext;
import tech.kayys.numou.security.adapter.CurrentSecurity;

import java.util.Objects;
import java.util.Optional;

/** Supplies operator identity exclusively from Numou's verified request security context. */
@ApplicationScoped
public class NumouNotificationOperationsContext implements NotificationOperationsContext {
    private final CurrentSecurity currentSecurity;

    @Inject
    public NumouNotificationOperationsContext(CurrentSecurity currentSecurity) {
        this.currentSecurity = Objects.requireNonNull(currentSecurity, "currentSecurity is required");
    }

    @Override
    public Optional<Operator> currentOperator() {
        try {
            var verified = currentSecurity.require();
            return Optional.of(new Operator(verified.tenantId(), verified.principal().id().value()));
        } catch (IllegalStateException noVerifiedRequestContext) {
            return Optional.empty();
        }
    }
}
