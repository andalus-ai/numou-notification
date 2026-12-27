package tech.kayys.numou.notification.adapter.security;

import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tech.kayys.numou.notification.application.NotificationFanoutOperationsService;
import tech.kayys.numou.notification.application.port.NotificationOperationsAuthorizer;
import tech.kayys.numou.security.adapter.CurrentSecurity;
import tech.kayys.numou.security.application.authz.AuthorizationService;
import tech.kayys.numou.security.domain.valueobject.ActionType;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Adapts Notification's explicit operator permissions to Numou Security's
 * asynchronous authorization and audited-denial API.
 */
@ApplicationScoped
public class NumouNotificationOperationsAuthorizer implements NotificationOperationsAuthorizer {
    public static final String DEAD_LETTER_RESOURCE = "NotificationFanoutDeadLetter";
    public static final String REPLAY_RESOURCE = "NotificationFanoutReplay";

    private final CurrentSecurity currentSecurity;
    private final AuthorizationService authorizationService;

    @Inject
    public NumouNotificationOperationsAuthorizer(CurrentSecurity currentSecurity,
            AuthorizationService authorizationService) {
        this.currentSecurity = Objects.requireNonNull(currentSecurity, "currentSecurity is required");
        this.authorizationService = Objects.requireNonNull(authorizationService, "authorizationService is required");
    }

    @Override
    public CompletionStage<Boolean> isAllowed(UUID tenantId, UUID principalId, String permission) {
        tech.kayys.numou.security.application.context.SecurityContext verified;
        try {
            verified = currentSecurity.require();
        } catch (IllegalStateException noVerifiedRequestContext) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }

        // Do not authorize caller-supplied identity arguments against another request's context.
        if (!verified.tenantId().equals(tenantId)
                || !verified.principal().id().value().equals(principalId)) {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }

        final ActionType action;
        final String resource;
        if (NotificationFanoutOperationsService.READ_PERMISSION.equals(permission)) {
            action = ActionType.READ;
            resource = DEAD_LETTER_RESOURCE;
        } else if (NotificationFanoutOperationsService.REPLAY_PERMISSION.equals(permission)) {
            action = ActionType.PERFORM;
            resource = REPLAY_RESOURCE;
        } else {
            return java.util.concurrent.CompletableFuture.completedFuture(false);
        }

        return authorizationService.require(verified, action, resource, "")
                .subscribeAsCompletionStage()
                .handle((ignored, failure) -> failure == null);
    }
}
