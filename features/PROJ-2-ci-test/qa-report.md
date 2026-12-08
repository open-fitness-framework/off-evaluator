# QA Report: PROJ-2 CI and Test Environment (#4)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-08 · **Commit:** `d14ba99` and later (first full CI run on `839bbf3`, run 48149959183)

## Result
**Production-ready:** Yes
- Acceptance criteria: 12 of 12 testable before the merge passed; AC-11 and AC-13 are checked after the merge
- Bugs: Critical 0 · High 0 · Medium 0 · Low 1 (fixed during QA, B-1)

## Acceptance Criteria
- ✅ AC-1: `delivery.yml` now runs on `pull_request` and on `push` to `main` (only the two triggers changed). On PR #5 the run was green: `delivery / Konfiguration`, `delivery / Checks, Image, Test-Umgebung` (all checks on Java 21, image build, Trivy scan, test environment, E2E) and `delivery / Checks (Java 25)` (all checks on Java 25, 22 + 5 tests green).
- ✅ AC-2: on a throwaway copy with a formatting break and a NullAway finding, factory-pipelines' `run-checks.sh` failed with exit 1, the summary listed every check (`format` ❌, `verify` ❌, the four others ✅) and the log named `[NullAway] returning @Nullable expression…`. Found and fixed B-1 for this.
- ✅ AC-3: `.factory/delivery.json` with an extra key `bogusKey` → `check-jsonschema` against the v0.4.0 schema fails: "Additional properties are not allowed ('bogusKey' was unexpected)".
- ✅ AC-4: `hadolint --failure-threshold error Dockerfile` reports nothing. Runtime `eclipse-temurin:21-jre` (pinned by digest), `USER 10001:10001`, `ARG GIT_COMMIT` / `ARG APP_VERSION` (labels and `OVA_COMMIT` / `OVA_VERSION`), entrypoint `java -XX:MaxRAMPercentage=60 … -jar /opt/ova/ova.jar`, default command `serve`; the `migrate` service in the test environment runs `ova migrate` from the same image.
- ✅ AC-5: in CI, `deploy/compose.test.yml` started PostgreSQL 19 (healthy), `migrate` exited successfully, then `ova` (`mem_limit: 1g`) started; the pipeline's probe got 200 from `/livez` and `/readyz`.
- ✅ AC-6: locally with the runnable JAR: PostgreSQL stopped while `ova serve` runs → `/livez` 200 (3 ms), `/readyz` 503 after about 2 s. Covered by `OvaServerTest.liveButNotReadyWhenTheDatabaseIsUnreachable`.
- ✅ AC-7: `DatabaseMigratorIntegrationTest` (embedded PostgreSQL 19) runs the migration setup of `ova migrate` (shipped location, a test-only migration, idempotence, unreachable database); green in `factory-verify` and in both CI jobs.
- ✅ AC-8: CI ran `./mvnw -B -pl off-evaluator-e2e -Pe2e verify` with `BASE_URL=http://localhost:8080`: 2 tests green; `/openapi.json` validates against the vendored OpenAPI 3.1 meta-schema. A deliberately broken document produced violations (the validator does reject). Without `BASE_URL` the profile fails; in plain `verify` the E2E tests are skipped.
- ✅ AC-9: `.factory/setup.json` checks: `format`, `verify`, `delivery-config`, `workflows`, `dockerfile`, `compose-test`; no other check compiles or tests; `factory-verify` green.
- ✅ AC-10: `.github/dependabot.yml`: weekly for `maven` (`/`, all modules through the parent), `github-actions`, `docker` (`/`) and `docker-compose` (`/deploy`); valid against the Dependabot schema.
- ⏳ AC-11: docs-only skipping comes from factory-pipelines v0.4.0 (`scope.sh`, default patterns `docs/**`, `features/**`, `*.md`; no `docs` key set). Checked on a docs-only PR after the merge.
- ✅ AC-12: no test, build step or check reads `docs/` or `features/` (Dockerfile copies only the build files and modules; `.dockerignore` excludes both); no `docs` key in `.factory/setup.json`.
- ⏳ AC-13: `environments` has only `test`, so a push to `main` builds and deploys nothing. Checked after the merge.
- ✅ AC-14: only test values: `deploy/test-secrets/ova-db-password` (`test-only-db-password`), `deploy/test-secrets/health-token` (`test-health-token`); no secret in workflow, Dockerfile or tests (test databases are embedded and use a placeholder password). gitleaks green locally and in CI.

## Edge Cases
- ✅ EC-1: `.mvn/maven.config` retries stay; the Dockerfile runs the wrapper with `WGETRC=/src/.mvn/wgetrc`; factory-pipelines adds its own retries in CI.
- ✅ EC-2: build stage `FROM --platform=$BUILDPLATFORM`; Maven never runs under emulation; base images pinned by multi-platform index digest.
- ✅ EC-3: see AC-2: every check appears with its result.

## Bugs
- **B-1 (Low, fixed):** with `install` = `./mvnw -DskipTests install`, a compile finding (Error Prone / NullAway) failed the *install* step, so no check ran and the summary did not name the failing check (AC-2, EC-3). · Fix: `install` is now `./mvnw -B -q validate` (wrapper download and enforcer only); `verify` compiles and tests the whole reactor itself, and the E2E module needs nothing installed. Re-tested: summary shows `format` ❌, `verify` ❌ and all others.

## Security
- No findings. Secrets are read only from files (`OVA_DATABASE_PASSWORD_FILE`); error messages name the setting, never the value; `DatabaseSettings.toString()` masks the password (tested). The probes return no details. The image runs as non-root; Trivy found no critical CVE.

## Notes
- Until PROJ-13 sets up logging, `ova serve` prints SLF4J's and Javalin's "no logger" notices and Flyway logs through `java.util.logging` on stderr. No secret appears in them (Flyway masks the JDBC URL).
- Flyway 13 warns that PostgreSQL 19 is newer than the version it is verified with (18); the migration setup works on 19 locally and in CI.

## Automated Tests
- Unit/integration: core 5 (incl. 4 on embedded PostgreSQL), server 22 (configuration, probes with a reachable and an unreachable database, OpenAPI serving, `ova migrate` / `ova serve` / usage / version); coverage gates met (core ≥ 90 % / 85 %, server set to ≥ 90 % lines / 75 % branches).
- E2E: 2 tests in `off-evaluator-e2e` against the built image in CI.

## Screenshots
None: no visible user interface.
