# Quarkus 4 Migration

## Target

Target Quarkus 4.0.x, aligned to the shared Numou platform's selected 4.0 patch, with Java 21 as the minimum runtime/compiler baseline. The shared `numou-framework` parent owns the platform BOM and Maven plugin versions.

Do not add local versions to Quarkus extensions. Upgrade the shared parent/BOM first, then migrate and validate this capability in the same compatible Numou workspace.

## Current repository findings

- The root POM inherits `tech.kayys.numou:numou-framework:0.1.0-SNAPSHOT` through `../core/framework/pom.xml`.
- That parent is outside this repository, so the Quarkus platform version and compiler configuration cannot be safely changed from this repository alone.
- The REST adapter uses Quarkus extension coordinates such as `quarkus-rest` and `quarkus-rest-jackson`; verify their managed versions through the shared Quarkus 4 BOM.
- `notification-provider-http` directly pins Jackson Databind 2.18.3. This is a migration risk because Quarkus 4 uses Jackson 3. Audit provider source imports and serialization contracts before changing it. Prefer keeping serialization behind the provider adapter and avoiding Jackson types in public APIs.
- README was a placeholder and this repository did not contain an `AGENTS.md`; this milestone adds architecture and migration guidance.

## Required migration work

### 1. Platform alignment
- Upgrade the shared `numou-framework` parent to the selected Quarkus 4.0.x patch.
- Set Java release/toolchain to 21 or newer in the shared parent.
- Verify all Quarkus extensions used by this capability exist in the target platform BOM.
- Remove leaf-module Quarkus versions and avoid duplicate platform BOM imports.

### 2. Jakarta and CDI
- Search all sources/tests for legacy `javax.*` EE imports and migrate to supported `jakarta.*` APIs.
- Review CDI 5 bean discovery, qualifiers, alternatives and lifecycle behavior.
- Verify security identity and authorization tests against the Quarkus 4 security stack.

### 3. Jackson 3
- Audit all Jackson imports and serialization/deserialization behavior.
- Migrate Jackson 2 APIs to Jackson 3 where used with Quarkus REST JSON integration.
- Review renamed packages, modules, custom serializers/deserializers, date/time handling, unknown-property behavior and polymorphic payloads.
- Do not leak Jackson classes into domain/application contracts.
- Keep an explicit Jackson 2 dependency only if a provider boundary demonstrably requires it and classpath isolation is proven.

### 4. Persistence
- Review Hibernate ORM 8 / Jakarta Persistence 4 changes only if ORM is used; this repository currently declares JDBC persistence and PostgreSQL directly.
- Validate JDBC driver compatibility, transaction boundaries, migration scripts, locking/lease queries and Testcontainers.
- Ensure database integration tests cover concurrent delivery claims and tenant isolation.

### 5. Vert.x and asynchronous APIs
- Search for direct Vert.x APIs, Mutiny Vert.x bindings, callbacks and reactive SQL clients.
- Migrate direct Vert.x 4 callback usage to Vert.x 5 Future-based APIs where present.
- Keep blocking provider calls off event-loop threads; use bounded worker execution or supported virtual-thread execution where appropriate.

### 6. Observability
- Review Quarkus 4 OpenTelemetry defaults: OTLP protocol/port, trace sampling and metric naming.
- Avoid enabling duplicate Micrometer and OpenTelemetry metric pipelines.
- Preserve tenant-safe, low-cardinality labels; never put recipient IDs, tokens, payloads or arbitrary tenant identifiers into metric labels.

## Validation gates

Run from the supported Numou Maven workspace using Java 21:
- Maven effective POM inspection confirms Quarkus 4 BOM/plugin alignment.
- Full reactor compile and unit tests.
- Quarkus REST adapter startup and endpoint tests.
- PostgreSQL/Testcontainers integration tests and migration scripts if present.
- Security and tenant-isolation tests.
- Provider contract tests using fakes; no live credentials in CI.
- Dependency convergence and vulnerability scan.
- Native build only if native support is part of the published contract.

Record exact commands, Java version, Quarkus version, commit SHA and results. Do not mark migration complete while the shared parent remains on Quarkus 3 or while any migration gate is unverified.
