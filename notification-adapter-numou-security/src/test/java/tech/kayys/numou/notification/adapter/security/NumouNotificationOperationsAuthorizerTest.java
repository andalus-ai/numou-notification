package tech.kayys.numou.notification.adapter.security;

import io.smallrye.mutiny.Uni;
import org.junit.jupiter.api.Test;
import tech.kayys.numou.notification.application.NotificationFanoutOperationsService;
import tech.kayys.numou.security.adapter.CurrentSecurity;
import tech.kayys.numou.security.application.authz.AuthorizationService;
import tech.kayys.numou.security.application.authz.GrantResolver;
import tech.kayys.numou.security.application.context.SecurityContext;
import tech.kayys.numou.security.domain.audit.AuditEntry;
import tech.kayys.numou.security.domain.authorization.Permission;
import tech.kayys.numou.security.domain.authorization.Principal;
import tech.kayys.numou.security.domain.identifier.PrincipalId;
import tech.kayys.numou.security.spi.port.AuditPort;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NumouNotificationOperationsAuthorizerTest {
    private static final UUID TENANT = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID PRINCIPAL = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    @Test
    void mapsReadAndReplayToDistinctCanonicalSecurityActions() {
        var verified = verifiedContext();
        var grants = (GrantResolver) context -> Uni.createFrom().item(Set.of(
                Permission.of(NumouNotificationOperationsAuthorizer.DEAD_LETTER_RESOURCE, "READ"),
                Permission.of(NumouNotificationOperationsAuthorizer.REPLAY_RESOURCE, "PERFORM")));
        var authorizer = authorizer(verified, grants);

        assertTrue(await(authorizer.isAllowed(TENANT, PRINCIPAL,
                NotificationFanoutOperationsService.READ_PERMISSION)));
        assertTrue(await(authorizer.isAllowed(TENANT, PRINCIPAL,
                NotificationFanoutOperationsService.REPLAY_PERMISSION)));
        assertFalse(await(authorizer.isAllowed(TENANT, PRINCIPAL, "notification.unknown")));
    }

    @Test
    void rejectsTenantOrPrincipalThatDoesNotMatchVerifiedRequestContext() {
        var authorizer = authorizer(verifiedContext(),
                context -> Uni.createFrom().item(Set.of(Permission.of(
                        NumouNotificationOperationsAuthorizer.DEAD_LETTER_RESOURCE, "READ"))));

        assertFalse(await(authorizer.isAllowed(UUID.randomUUID(), PRINCIPAL,
                NotificationFanoutOperationsService.READ_PERMISSION)));
        assertFalse(await(authorizer.isAllowed(TENANT, UUID.randomUUID(),
                NotificationFanoutOperationsService.READ_PERMISSION)));
    }

    @Test
    void returnsFalseWhenNoVerifiedRequestContextExists() {
        CurrentSecurity current = new CurrentSecurity() {
            @Override
            public SecurityContext require() {
                throw new IllegalStateException("No authenticated security context on this request");
            }
        };
        var authorizer = new NumouNotificationOperationsAuthorizer(current,
                new AuthorizationService(context -> Uni.createFrom().item(Set.of()), noOpAudit()));
        assertFalse(await(authorizer.isAllowed(TENANT, PRINCIPAL,
                NotificationFanoutOperationsService.READ_PERMISSION)));
    }

    @Test
    void deniedDecisionUsesSecurityAuditPathAndReturnsFalse() {
        var auditCalls = new java.util.concurrent.atomic.AtomicInteger();
        var audit = new AuditPort() {
            @Override public Uni<Void> append(AuditEntry entry) {
                auditCalls.incrementAndGet();
                return Uni.createFrom().voidItem();
            }
            @Override public Uni<Void> appendAll(List<AuditEntry> entries) { return Uni.createFrom().voidItem(); }
            @Override public Uni<List<AuditEntry>> findByResource(String resource, String resourceId) {
                return Uni.createFrom().item(List.of());
            }
        };
        var verified = verifiedContext();
        CurrentSecurity current = new CurrentSecurity() {
            @Override public SecurityContext require() { return verified; }
        };
        var authorizer = new NumouNotificationOperationsAuthorizer(current,
                new AuthorizationService(context -> Uni.createFrom().item(Set.of()), audit));

        assertFalse(await(authorizer.isAllowed(TENANT, PRINCIPAL,
                NotificationFanoutOperationsService.READ_PERMISSION)));
        assertEquals(1, auditCalls.get());
    }

    @Test
    void roleDefaultsKeepReadAndReplayGrantsSeparateAndOptIn() {
        var matrix = NotificationOperatorRolePermissions.defaults();
        var reader = matrix.permissionsFor(Set.of(NotificationOperatorRolePermissions.READER_ROLE));
        var replayer = matrix.permissionsFor(Set.of(NotificationOperatorRolePermissions.REPLAYER_ROLE));
        var admin = matrix.permissionsFor(Set.of(NotificationOperatorRolePermissions.ADMIN_ROLE));

        assertTrue(reader.contains(Permission.of(NumouNotificationOperationsAuthorizer.DEAD_LETTER_RESOURCE, "READ")));
        assertFalse(reader.contains(Permission.of(NumouNotificationOperationsAuthorizer.REPLAY_RESOURCE, "PERFORM")));
        assertFalse(replayer.contains(Permission.of(NumouNotificationOperationsAuthorizer.DEAD_LETTER_RESOURCE, "READ")));
        assertTrue(replayer.contains(Permission.of(NumouNotificationOperationsAuthorizer.REPLAY_RESOURCE, "PERFORM")));
        assertTrue(admin.containsAll(reader));
        assertTrue(admin.containsAll(replayer));
    }

    private static NumouNotificationOperationsAuthorizer authorizer(SecurityContext verified, GrantResolver grants) {
        CurrentSecurity current = new CurrentSecurity() {
            @Override
            public SecurityContext require() {
                return verified;
            }
        };
        return new NumouNotificationOperationsAuthorizer(current, new AuthorizationService(grants, noOpAudit()));
    }

    private static SecurityContext verifiedContext() {
        return new SecurityContext(Principal.of(PrincipalId.of(PRINCIPAL), "operator", TENANT),
                TENANT, Set.of("notification-operations-admin"), "127.0.0.1");
    }

    private static AuditPort noOpAudit() {
        return new AuditPort() {
            @Override public Uni<Void> append(AuditEntry entry) { return Uni.createFrom().voidItem(); }
            @Override public Uni<Void> appendAll(List<AuditEntry> entries) { return Uni.createFrom().voidItem(); }
            @Override public Uni<List<AuditEntry>> findByResource(String resource, String resourceId) {
                return Uni.createFrom().item(List.of());
            }
        };
    }

    private static boolean await(java.util.concurrent.CompletionStage<Boolean> stage) {
        return stage.toCompletableFuture().join();
    }
}
