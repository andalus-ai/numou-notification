# Quarkus 4 Migration

## Platform baseline verified

The canonical platform configuration is maintained in andalus-ai/numu:

- Shared build parent: tech.kayys.numou:numou-parent:0.1.0-SNAPSHOT, at core/parent/pom.xml.
- Core framework aggregator: tech.kayys.numou:numou-framework:0.1.0-SNAPSHOT, at core/pom.xml.
- Both currently declare Java 21 and Quarkus platform version 4.0.2.
- The shared parent imports the Quarkus BOM and manages compiler, Surefire and other shared build plugin versions.

The extracted Notification capability should inherit numou-parent directly. It should not inherit the Core reactor aggregator or introduce its own Quarkus BOM.

## Repository correction

The Notification root POM previously inherited numou-framework with relative path ../core/framework/pom.xml. That path does not match the canonical Core repository layout, where the framework aggregator is core/pom.xml and the actual shared build parent is core/parent/pom.xml.

The corrected root POM inherits numou-parent and uses ../numu/core/parent/pom.xml for a local workspace where the numu and numou-notification checkouts are siblings. An isolated checkout must resolve the published parent from the configured Maven repository.

## Notification-specific migration risks

- The REST adapter uses Quarkus extension coordinates such as quarkus-rest, quarkus-rest-jackson, quarkus-arc, quarkus-security, and quarkus-hibernate-validator; these should be version-managed by the inherited Quarkus BOM.
- notification-provider-http directly pins Jackson Databind 2.18.3. This is a potential classpath/API conflict with the Quarkus 4 Jackson 3 stack. Do not blindly replace it: inspect source imports, provider serialization boundaries and tests, then either migrate to Jackson 3 or isolate a justified Jackson 2 dependency.
- Hibernate ORM 8 / Jakarta Persistence 4 review is conditional: the visible persistence module is JDBC-oriented, so focus first on JDBC driver, transaction, SQL locking and migration compatibility.
- Review all source/test imports for legacy javax.* APIs, direct Vert.x 4 APIs, Mutiny integration changes, and Quarkus 4 observability defaults.

## Required migration work

### 1. Dependency and API audit
- Inspect every module POM and effective dependency tree under the inherited Quarkus 4.0.2 BOM.
- Search production and test sources for Jackson 2, legacy javax.*, Vert.x 4 APIs and deprecated Quarkus APIs.
- Keep domain/application modules free of Quarkus, Jakarta REST, JDBC, provider SDK and serialization implementation dependencies.
- Verify the REST/Jackson extension artifacts resolve under the selected platform BOM.

### 2. Jakarta and CDI
- Migrate legacy Java EE imports to supported jakarta.* APIs where required.
- Review CDI bean discovery, qualifiers, alternatives and lifecycle behavior.
- Verify security identity and authorization tests against the Quarkus 4 security stack.

### 3. Jackson 3
- Audit Jackson imports and serialization/deserialization behavior in the HTTP provider and REST adapter.
- Migrate Jackson 2 APIs to Jackson 3 where integrated with Quarkus REST JSON.
- Review custom serializers/deserializers, date/time handling, unknown-property behavior and polymorphic payloads.
- Do not leak Jackson classes into domain/application contracts.
- Keep Jackson 2 only where a provider boundary demonstrably requires it and classpath isolation is tested.

### 4. Persistence and asynchronous execution
- Validate JDBC driver compatibility, transaction boundaries, schema migrations, SQL locking/lease queries and Testcontainers.
- Test concurrent delivery claims and tenant isolation.
- Search for direct Vert.x APIs and migrate incompatible Vert.x 4 usage to supported Vert.x 5 APIs.
- Keep blocking provider calls off event-loop threads; use bounded worker execution or supported virtual-thread execution where appropriate.

### 5. Observability
- Verify Quarkus 4 OpenTelemetry defaults, OTLP protocol/port, trace sampling and metric naming.
- Avoid duplicate Micrometer and OpenTelemetry metric pipelines.
- Use low-cardinality metric labels; never put recipient IDs, device tokens, payloads or arbitrary tenant identifiers into metric labels.

## Validation gates

Run from a workspace containing sibling numu and numou-notification checkouts, or resolve the published parent from GitHub Packages:
- Maven effective POM confirms numou-parent, Quarkus BOM 4.0.2 and Java release 21.
- Full Notification Maven reactor compile and unit tests.
- Quarkus REST adapter startup and endpoint tests.
- PostgreSQL integration tests and migration scripts.
- Security and tenant-isolation tests.
- Provider contract tests with deterministic fakes; no live credentials in CI.
- Dependency convergence and vulnerability scan.
- Native build only if native support is part of the published contract.

Record exact commands, Java version, resolved Quarkus version, commit SHA and results. Parent/BOM alignment is a prerequisite, not proof that source and runtime migration are complete.
