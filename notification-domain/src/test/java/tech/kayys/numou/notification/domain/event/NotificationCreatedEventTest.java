package tech.kayys.numou.notification.domain.event;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NotificationCreatedEventTest {
    @Test
    void exposesStableVersionedContentFreeEventIdentity() {
        UUID notificationId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-17T00:00:00Z");

        NotificationCreatedEvent event = new NotificationCreatedEvent(
                notificationId, tenantId, recipientId, "invoice.overdue", createdAt);

        assertEquals(notificationId, event.eventId());
        assertEquals(createdAt, event.occurredAt());
        assertEquals("notification.created", event.eventType());
        assertEquals("1.0", event.eventVersion().toString());
    }
}
