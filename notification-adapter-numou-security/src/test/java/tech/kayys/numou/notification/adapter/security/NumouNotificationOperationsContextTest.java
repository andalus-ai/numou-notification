package tech.kayys.numou.notification.adapter.security;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.security.adapter.CurrentSecurity;
import tech.kayys.numou.security.application.context.SecurityContext;
import tech.kayys.numou.security.domain.authorization.Principal;
import tech.kayys.numou.security.domain.identifier.PrincipalId;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NumouNotificationOperationsContextTest {
    @Test
    void exposesOnlyVerifiedTenantAndPrincipal() {
        UUID tenant = UUID.randomUUID();
        UUID principal = UUID.randomUUID();
        var security = new SecurityContext(Principal.of(PrincipalId.of(principal), "operator", tenant),
                tenant, Set.of("notification-operations-reader"), "127.0.0.1");
        CurrentSecurity current = new CurrentSecurity() {
            @Override public SecurityContext require() { return security; }
        };

        var operator = new NumouNotificationOperationsContext(current).currentOperator().orElseThrow();
        assertEquals(tenant, operator.tenantId());
        assertEquals(principal, operator.principalId());
    }

    @Test
    void isEmptyOutsideVerifiedRequest() {
        CurrentSecurity current = new CurrentSecurity() {
            @Override public SecurityContext require() {
                throw new IllegalStateException("No authenticated security context on this request");
            }
        };
        assertTrue(new NumouNotificationOperationsContext(current).currentOperator().isEmpty());
    }
}
