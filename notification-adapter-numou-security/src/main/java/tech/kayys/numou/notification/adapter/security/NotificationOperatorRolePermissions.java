package tech.kayys.numou.notification.adapter.security;

import tech.kayys.numou.security.application.authz.RolePermissionMatrix;
import tech.kayys.numou.security.domain.valueobject.ActionType;

/**
 * Opt-in role grants for Notification operations.
 *
 * <p>Hosts must merge this matrix into their configured RolePermissionMatrix;
 * the adapter deliberately does not broaden the platform's global defaults.
 */
public final class NotificationOperatorRolePermissions {
    public static final String READER_ROLE = "notification-operations-reader";
    public static final String REPLAYER_ROLE = "notification-operations-replayer";
    public static final String ADMIN_ROLE = "notification-operations-admin";

    private NotificationOperatorRolePermissions() { }

    public static RolePermissionMatrix defaults() {
        return RolePermissionMatrix.builder()
                .grant(READER_ROLE, ActionType.READ, NumouNotificationOperationsAuthorizer.DEAD_LETTER_RESOURCE)
                .grant(REPLAYER_ROLE, ActionType.PERFORM, NumouNotificationOperationsAuthorizer.REPLAY_RESOURCE)
                .grant(ADMIN_ROLE, ActionType.READ, NumouNotificationOperationsAuthorizer.DEAD_LETTER_RESOURCE)
                .grant(ADMIN_ROLE, ActionType.PERFORM, NumouNotificationOperationsAuthorizer.REPLAY_RESOURCE)
                .build();
    }
}
