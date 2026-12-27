package tech.kayys.numou.notification.adapter.quarkus.jdbc;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import tech.kayys.numou.notification.application.port.PushDeviceRepository;
import tech.kayys.numou.notification.application.port.NotificationFanoutRequestRepository;
import tech.kayys.numou.notification.application.port.NotificationFanoutOperationsRepository;
import tech.kayys.numou.notification.application.port.NotificationRepository;
import tech.kayys.numou.notification.application.port.PushTokenProtector;
import tech.kayys.numou.notification.persistence.jdbc.AesGcmPushTokenProtector;
import tech.kayys.numou.notification.persistence.jdbc.JdbcPushDeviceRepository;
import tech.kayys.numou.notification.persistence.jdbc.PushTokenKeyProvider;
import tech.kayys.numou.notification.persistence.jdbc.JdbcNotificationRepository;
import tech.kayys.numou.notification.persistence.jdbc.JdbcNotificationFanoutRequestRepository;
import tech.kayys.numou.notification.persistence.jdbc.JdbcNotificationFanoutOperationsRepository;
import tech.kayys.numou.reliability.spi.port.JdbcOutboxAppendPort;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * Production CDI composition for encrypted push-device and durable fan-out persistence.
 *
 * <p>The host owns the DataSource and key lifecycle. In particular, this
 * adapter intentionally has no default or development key provider.
 */
@ApplicationScoped
public class NotificationJdbcComposition {
    /** Requires the host's canonical Numou Reliability JDBC appender; there is no best-effort fallback. */
    @Produces
    @ApplicationScoped
    public NotificationRepository notificationRepository(DataSource dataSource, JdbcOutboxAppendPort outboxAppender) {
        return new JdbcNotificationRepository(
                Objects.requireNonNull(dataSource, "host DataSource is required"),
                Objects.requireNonNull(outboxAppender, "canonical Reliability JDBC appender is required"));
    }

    @Produces
    @ApplicationScoped
    public NotificationFanoutRequestRepository notificationFanoutRequestRepository(DataSource dataSource) {
        return new JdbcNotificationFanoutRequestRepository(
                Objects.requireNonNull(dataSource, "host DataSource is required"));
    }

    @Produces
    @ApplicationScoped
    public NotificationFanoutOperationsRepository notificationFanoutOperationsRepository(DataSource dataSource) {
        return new JdbcNotificationFanoutOperationsRepository(
                Objects.requireNonNull(dataSource, "host DataSource is required"));
    }

    @Produces
    @ApplicationScoped
    public PushTokenProtector pushTokenProtector(PushTokenKeyProvider keyProvider) {
        return new AesGcmPushTokenProtector(
                Objects.requireNonNull(keyProvider, "host PushTokenKeyProvider is required"));
    }

    @Produces
    @ApplicationScoped
    public PushDeviceRepository pushDeviceRepository(
            DataSource dataSource,
            PushTokenProtector tokenProtector) {
        return new JdbcPushDeviceRepository(
                Objects.requireNonNull(dataSource, "host DataSource is required"),
                Objects.requireNonNull(tokenProtector, "PushTokenProtector is required"));
    }
}
