package tech.kayys.numou.notification.application.port;

import java.util.UUID;

/** Delegates operator permission checks to the host's canonical authorization capability. */
@FunctionalInterface
public interface NotificationOperationsAuthorizer {
    boolean isAllowed(UUID tenantId, UUID principalId, String permission);
}
