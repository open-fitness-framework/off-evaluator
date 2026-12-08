# Design: PROJ-2 CI and Test Environment

**Spec:** [spec.md](spec.md)

## A) Components

```
Repository
+-- .github/workflows/delivery.yml      caller of factory-pipelines v0.4.0, now also on pull_request and push to main
+-- .github/dependabot.yml              weekly updates: Maven, GitHub Actions, Docker
+-- .factory/setup.json                 checks format, verify, delivery-config, workflows, dockerfile, compose-test; command e2e
+-- Dockerfile                          build stage (JDK 21, on the build machine's platform) -> runtime (JRE 21, non-root)
+-- .dockerignore                       from the factory-pipelines template, plus build output
+-- deploy/compose.test.yml             PostgreSQL -> migrate (ova migrate) -> ova (ova serve, 1 GB limit)
+-- deploy/test-secrets/                two files with recognizable test values (database password, health token)
+-- off-evaluator-core
|   +-- db: database settings and the migration runner (Flyway, SQL files in db/migration; none yet)
|   +-- test: integration test on embedded PostgreSQL
+-- off-evaluator-server
|   +-- cli: the `ova` command with `serve` and `migrate`
|   +-- http: /livez, /readyz, /openapi.json
|   +-- openapi/openapi.yaml            hand-written OpenAPI 3.1 document, served as JSON
|   +-- builds the runnable JAR (all dependencies in one file)
+-- off-evaluator-e2e
    +-- test against BASE_URL: /openapi.json is a valid OpenAPI 3.1 document (only with the profile e2e)
```

## B) Data Model

No tables yet. `ova migrate` runs the Flyway migration setup against the configured database; the first migration with tables comes with PROJ-4. Flyway keeps its own history table once a migration exists.

Configuration (environment, names from `docs/operations.md`): `OVA_DATABASE_URL` (JDBC URL without credentials), `OVA_DATABASE_USER`, `OVA_DATABASE_PASSWORD_FILE` (file with the password, one trailing line break ignored). In the test environment the password and the health token come from files mounted into the containers.

## C) Technical Decisions

- **The pipeline is factory-pipelines, not our own:** the caller workflow only gets its two triggers. Docs-only skipping, already-verified skipping, the Java 25 job, the summary with every check, the image build, the security scan and the test environment all come from v0.4.0.
- **One image, two commands:** the image starts `java -XX:MaxRAMPercentage=60 -jar ova.jar`; the default argument is `serve`, `migrate` is passed as the command. So the test environment runs `ova migrate` and `ova serve` from exactly the built image.
- **Build on the build machine's platform:** Maven runs on `$BUILDPLATFORM`, the JAR is the same for every platform; only the JRE stage is per platform. Base images are pinned by digest of their multi-platform index, so the arm64 release (PROJ-10) uses the same pin.
- **`/readyz` checks only the database connection** (a pooled connection that answers within 2 seconds). The pool is created without connecting, so `ova serve` starts and `/livez` answers 200 even while PostgreSQL is down; `/readyz` then answers 503. PROJ-3 adds the migration check, `/health` and its components.
- **`ova serve` never migrates.** Flyway is only loaded by `ova migrate`.
- **OpenAPI document as YAML in resources, served as JSON:** the server reads `openapi.yaml` once at start and serves it at `/openapi.json`. This needs Jackson 3's YAML module (same Jackson generation, no Jackson 2).
- **E2E tests only run on purpose:** in `./mvnw verify` the E2E module compiles but does not run its tests; the `e2e` command activates the profile `e2e` and then a missing `BASE_URL` fails the run instead of skipping silently.
- **The OpenAPI 3.1 meta-schema is vendored** into the E2E test resources (from spec.openapis.org, Apache 2.0), so the E2E test needs no network apart from `BASE_URL`.
- **Integration tests on embedded PostgreSQL** (`io.zonky.test`), in the same Maven run as the unit tests, so they run in `factory-verify` (no Docker) and in CI alike.
- **Test secrets as files under `deploy/test-secrets/`**, mounted with Compose `secrets`. Their values say that they are test values; nothing secret is committed.
- **No logging setup yet:** JSON logging with the event catalogue comes with PROJ-13. Until then the commands write their few messages to stderr.

## D) Dependencies

- `off-evaluator-core`: Flyway (core and PostgreSQL support) and the PostgreSQL JDBC driver; test: embedded PostgreSQL.
- `off-evaluator-server`: Javalin 7, picocli, HikariCP, PostgreSQL JDBC driver, Jackson 3 databind and YAML (OpenAPI document); test: embedded PostgreSQL. Maven Shade builds the runnable JAR.
- `off-evaluator-e2e` (test only): Jackson 3, networknt json-schema-validator (both already planned in `docs/stack.md` / the parent POM).

## E) Backend Needed?

Yes, minimal: `ova serve` with three public endpoints and `ova migrate`, because the pipeline's test environment checks `/livez`, `/readyz` and runs the E2E tests against the image.

## F) Operations

- **New dependencies → health check:** PostgreSQL, already planned as `db` (critical) in `health.components`; here only as the `/readyz` connection check, PROJ-3 builds the component.
- **New state → `state`:** none (no tables yet; `state` stays empty because nothing is deployed from this repo).
- **New secrets (names only):** none new; `OVA_DATABASE_PASSWORD_FILE` and `HEALTH_TOKEN_FILE` are already in `docs/operations.md`.
- **Feature flag:** none.
- **Pipeline files changed:** `.github/workflows/delivery.yml` (triggers), `.github/dependabot.yml` (new), `deploy/compose.test.yml` and `deploy/test-secrets/` (new). `.factory/delivery.json` stays unchanged.

## Decision Log

- **Decision:** test secrets as committed files with test values, mounted via Compose `secrets` | **Alternative:** inline Compose `configs` with `content` | **Trade-off:** two small files more, but the oldest, most widely supported Compose mechanism and the same `…_FILE` path as in the combined deployment (2026-12-08)
- **Decision:** `/readyz` = database connection only | **Alternative:** also the newest migration applied | **Trade-off:** simpler now; PROJ-3 adds it with the other components (2026-12-08)
- **Decision:** E2E tests behind a Maven profile | **Alternative:** skip when `BASE_URL` is missing | **Trade-off:** a misconfigured CI run fails loudly instead of passing without tests (2026-12-08)
- **Decision:** runnable JAR with Maven Shade (services files merged, so Flyway and Jetty find their plug-ins) | **Alternative:** thin JAR plus `lib/` folder | **Trade-off:** one file for image and release, as the release component expects (2026-12-08)
