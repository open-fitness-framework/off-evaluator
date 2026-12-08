# PROJ-2: CI and Test Environment

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-08

## Dependencies
- PROJ-1 (Conventions check)

## Prerequisites (human)
- [x] GitHub Actions is allowed in the repo, including reusable workflows from `thorsten-reitz/factory-pipelines` (Settings → Actions → General)
- [x] GitHub Packages (GHCR) is not blocked for the repo or organization

## User Stories
- As the project owner I want every pull request to run checks on Java 21 and 25, the image build and E2E tests against exactly the built image automatically so that I only merge tested changes.
- As the factory I want CI to run the same checks as `factory-verify` so that green locally and green in CI mean the same.
- As the project owner I want a pull request that only changes documentation to pass its required checks within a minute so that docs and spec work does not wait for a full build.

## Out of Scope
- The full health standard with `/health` and components (PROJ-3); only a minimal `/livez` and `/readyz` here, because the test environment checks them
- The policy store schema (PROJ-4): `ova migrate` exists here, the first migration with tables comes with PROJ-4
- Deploy, staging and production (up to the combined OFE + OFC + OVA deployment)
- The release (PROJ-10) and the OFC example environment in CI (PROJ-11, PROJ-14)
- Pipeline logic of its own in the project: the logic lives in `factory-pipelines`; no own `ci.yml`, no `paths-ignore`, no docs-only script

## Acceptance Criteria
- [ ] AC-1: Given a pull request is opened or updated, when GitHub starts the workflows, then `.github/workflows/delivery.yml` runs automatically with config validation, all checks from `.factory/setup.json` on Java 21, the image build and the test environment, and `delivery / Checks (Java 25)` runs the checks on Java 25; the run on this spec's PR is green in both jobs.
- [ ] AC-2: Given a change that breaks formatting or introduces an Error Prone or NullAway finding, when CI runs, then it fails and the job summary names the failing check; every check is shown with its result, not just the first red one.
- [ ] AC-3: Given `.factory/delivery.json` contains an unknown key, when the check `delivery-config` runs, then it fails and the message names the key.
- [ ] AC-4: Given the repo, when `hadolint --failure-threshold error Dockerfile` runs, then it reports no error; the image is based on Eclipse Temurin 21 JRE, runs as a non-root user, accepts the build arguments `GIT_COMMIT` and `APP_VERSION`, sizes the heap with `-XX:MaxRAMPercentage=60`, has the default command `ova serve` and also runs `ova migrate`.
- [ ] AC-5: Given the test environment from `deploy/compose.test.yml` runs with the built image (PostgreSQL, the `migrate` service running `ova migrate`, then the OVA running `ova serve` with a 1 GB memory limit), when `/livez` and `/readyz` are requested, then both answer with HTTP 200.
- [ ] AC-6: Given the OVA runs but PostgreSQL is unreachable, when `/livez` and `/readyz` are requested, then `/livez` answers 200 and `/readyz` answers 503.
- [ ] AC-7: Given an integration test in `off-evaluator-core` that starts embedded PostgreSQL and runs the migration setup of `ova migrate`, then it passes both in `factory-verify` (job container without Docker) and in CI.
- [ ] AC-8: Given the test environment runs, when CI runs the `e2e` command from `.factory/setup.json` with `BASE_URL`, then at least one E2E test in `off-evaluator-e2e` passes: `/openapi.json` is served and is a valid OpenAPI 3.1 document.
- [ ] AC-9: Given `factory-verify` runs, then `.factory/setup.json` contains the checks `format`, `verify`, `delivery-config`, `workflows`, `dockerfile` and `compose-test`, no other check that compiles or runs tests, and all of them are green.
- [ ] AC-10: Given `.github/dependabot.yml`, then Dependabot opens weekly update PRs for Maven (all modules), GitHub Actions and Docker.
- [ ] AC-11: Given a pull request that changes only files under `docs/**`, `features/**` or `*.md` in the repository root, when CI runs, then the job "Checks, Image, Test-Umgebung" and the Java 25 job skip their work and report success, so the required checks are satisfied; the whole run takes less than a minute. _(checked on a docs-only PR after merge)_
- [ ] AC-12: Given the repository, then no test, build step or check reads a file under `docs/` or `features/`, and `.factory/setup.json` has no `docs` key.
- [ ] AC-13: Given a push to `main`, when the workflow runs, then it builds the image and deploys nothing, because `.factory/delivery.json` has only the `test` environment. _(after merge)_
- [ ] AC-14: Given the repo, then neither the workflow nor `deploy/compose.test.yml` nor the `Dockerfile` nor any fixture contain secrets other than recognizable test values (e.g. `test-health-token`, a PostgreSQL password marked as test-only, keys generated at test time).

## Edge Cases
- EC-1: Maven Central answers `429` → retries from `.mvn/maven.config` (factory) and factory-pipelines (CI); the wrapper's download in the `Dockerfile` retries through `.mvn/wgetrc`.
- EC-2: The image build stage runs on another architecture than the runner → Maven runs on `$BUILDPLATFORM`, never under emulation; the JAR is the same for every platform.
- EC-3: A check is red → CI shows every check with its result in the summary, not just the first red one.

## Technical Requirements (optional)
- Caller workflow from `factory-pipelines/templates/delivery.yml` at version v0.4.0: enable the triggers `pull_request` and `push` (branch `main`), change nothing else (`java_versions: "21 25"`, `permissions` with `actions: read` and `concurrency` are already there from `/init`).
- `deploy/compose.test.yml` from `factory-pipelines/templates/compose.test.yml`, `.dockerignore` from `templates/dockerignore`. In the test environment the OVA is reachable at `environments.test.url` (`http://localhost:8080`); the health token and the database password are mounted as files.
- Database migrations run in the test environment as the `migrate` service before the OVA (`ova migrate`).
- `Dockerfile` following the stack pack `java-maven`: build stage `eclipse-temurin:21-jdk` with `--platform=$BUILDPLATFORM` and `WGETRC=/src/.mvn/wgetrc ./mvnw -B -q -DskipTests package`, runtime `eclipse-temurin:21-jre`, base images pinned by digest. `image.platforms` in `.factory/delivery.json` stays `linux/amd64` for pull requests; the release (PROJ-10) builds `linux/amd64` and `linux/arm64`.
- After the first run on this spec's PR, `delivery / Checks, Image, Test-Umgebung` and `delivery / Checks (Java 25)` become required checks in the ruleset "[tf] Require PR and status checks" (`docs/operations.md`, section 11). This is a step for the project owner, not a prerequisite: the checks only exist once this PR has run.

## Open Questions
- [ ] _none_

## Product Decisions
- A minimal `/livez` and `/readyz` are built here already, because the pipeline's test environment checks them. PROJ-3 builds the full standard (2026-12-08).
- CI runs entirely through factory-pipelines v0.4.0: Java 25 via `java_versions`, docs-only and already verified changes skipped in the job (2026-12-08).
