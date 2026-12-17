package tech.kayys.numou.notification.persistence.jdbc;

import tech.kayys.numou.event.domain.BusinessEvent;
import tech.kayys.numou.event.domain.valueobject.EventVersion;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Public, content-free event emitted when an inbox notification is first created.
 * Do not add title, body, device tokens, or provider credentials to this contract.
 */
public record NotificationCreatedEvent(
        UUID notificationId,
        UUID tenantId,
        UUID recipientId,
        String notificationType,
        Instant createdAt) implements BusinessEvent {

    public NotificationCreatedEvent {
        Objects.requireNonNull(notificationId, "notificationId is required");
        Objects.requireNonNull(tenantId, "tenantId is required");
        Objects.requireNonNull(recipientId, "recipientId is required");
        Objects.requireNonNull(notificationType, "notificationType is required");
        Objects.requireNonNull(createdAt, "createdAt is required");
    }

    @Override
    public UUID eventId() {
        return notificationId;
    }

    @Override
    public Instant occurredAt() {
        return createdAt;
    }

    @Override
    public String eventType() {
        return "notification.created";
    }

    @Override
    public EventVersion eventVersion() {
        return EventVersion.V1;
    }
}
