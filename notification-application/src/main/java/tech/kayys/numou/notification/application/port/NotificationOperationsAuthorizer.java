package tech.kayys.numou.notification.application.port;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Delegates operator permission checks to the host's canonical authorization capability. */
@FunctionalInterface
public interface NotificationOperationsAuthorizer {
    CompletionStage<Boolean> isAllowed(UUID tenantId, UUID principalId, String permission);
}
