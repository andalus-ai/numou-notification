# Notification operator security integration

## Verified identity

Operator identity is supplied by `NumouNotificationOperationsContext`, which reads only the request-scoped `CurrentSecurity` populated after token validation and tenant resolution. It never reads request headers, JWT claims, or request DTO fields.

The authorizer independently re-reads `CurrentSecurity` and requires its tenant and principal IDs to match the application-supplied verified operator. A mismatch, missing request context, unknown permission, or authorization infrastructure failure denies the operation.

## Canonical permission mapping

| Notification permission | Security action | Security resource |
| --- | --- | --- |
| `notification.fanout.dead-letter.read` | `READ` | `NotificationFanoutDeadLetter` |
| `notification.fanout.dead-letter.replay` | `PERFORM` | `NotificationFanoutReplay` |

Replay is a sensitive domain transition, not ordinary `UPDATE`. Security's `AuthorizationService.require` is used so denied attempts flow through its audit behavior. The adapter converts Mutiny's asynchronous result to JDK `CompletionStage`; it never blocks a Vert.x event loop.

## Opt-in role grants

The adapter exposes `NotificationOperatorRolePermissions.defaults()` with three explicit roles:

- `notification-operations-reader`: dead-letter read only.
- `notification-operations-replayer`: replay only.
- `notification-operations-admin`: both capabilities.

These grants are intentionally not merged into Numou Security's global defaults. A host that wants these roles must merge the matrix into its configured role matrix, for example:

```java
RolePermissionMatrix hostMatrix = existingHostMatrix
        .merge(NotificationOperatorRolePermissions.defaults());
```

The host remains responsible for assigning these roles through its identity/role administration workflow. Do not grant them to ordinary users or service accounts by default.

## HTTP integration boundary

This adapter provides verified context and authorization only. It does not expose an HTTP endpoint or make a REST resource public. A host may add protected REST resources after it confirms its authentication filter ordering, tenant resolution, role assignment, and endpoint-level error mapping. Resource methods should compose the application's `CompletionStage` APIs without blocking.

## Failure behavior

- Missing verified context: unauthenticated at the application boundary; authorizer independently denies.
- Tenant/principal mismatch: deny.
- Unknown permission: deny.
- Security decision denial or authorization infrastructure failure: deny.
- Security denial auditing remains owned by Numou Security.
- Repository access occurs only after a positive authorization result.
