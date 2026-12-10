# Design: PROJ-10 Release

**Spec:** [spec.md](spec.md)

## A) Components
```
Repository
+-- .github/workflows/release.yml      the component's template (java-release.yml @v0.4.2), one added trigger path
+-- .factory/release.json              what a release builds, checks and publishes (schema of v0.4.2)
+-- scripts/release/
|   +-- prepare                        the component's prepare template (CHANGELOG + POM versions + timestamp)
|   +-- test-image                     image test: compose test environment with exactly the built image + E2E suite
+-- CHANGELOG.md                       Keep a Changelog, "## [Unreleased]" = notes of 0.1.0
+-- pom.xml                            CycloneDX plugin pinned (SBOM of the runnable JAR)
+-- docs/operations.md                 sections 2, 8, 10, 11: release workflow, published files, runbook, human steps
```

How a release runs (all inside factory-pipelines v0.4.2):
```
tag vX.Y.Z / vX.Y.Z-rc.N / pull request / "Run workflow"
  stage 1 (no secrets)  checks on Java 21 and 25: versions, ./mvnw verify, --version probe,
                        adapter "info" check, reproducible JARs, release files (ova JAR + SBOM, adapter JAR)
                        image once for amd64 + arm64 → labels → scripts/release/test-image → Trivy
  stage 2 (environment "release", approval)  push tested image by digest, attestations,
                        GitHub Release with SHA256SUMS and verify commands, next-SNAPSHOT pull request (GitHub App)
```

## B) Data Model
No data. The release configuration is one JSON file:
- product name `off-evaluator`, Java versions 21 and 25
- module JARs whose `Implementation-Version` must equal the release version (core, server, adapter, e2e, and the adapter's runnable JAR)
- runnable JAR: the server's shaded JAR, published as `ova-{version}.jar`, probe `--version` → `ova {version}`, SBOM from the CycloneDX plugin, published and attested under the component's name `ova-{version}.cdx.json` (the asset name without `.jar`)
- image `ghcr.io/open-fitness-framework/off-evaluator`, `linux/amd64` + `linux/arm64`, test = `scripts/release/test-image`; rehearsal target left at the default (`…/off-evaluator-rehearsal`)
- one check: the adapter's `info --out <file>` reports the release version and `protocolVersion` 1
- one asset: the adapter's shaded JAR copied as `ova-conformance-adapter-{version}.jar`
- no `central`, no `environment` override (stays `release`)

## C) Technical Decisions
- **Templates verbatim:** `release.yml` and `scripts/release/prepare` are copied from factory-pipelines v0.4.2; the only change is the trigger path `scripts/release/**`, so a change to the image test also gets a dry run. Comments are translated to English (project language), the logic is unchanged.
- **Asset names by the component, not by renaming the build:** the build keeps its names (`off-evaluator-server-X.Y.Z-all.jar`); the component publishes it as `ova-X.Y.Z.jar` (`jar.asset`), and a one-line asset command copies the adapter JAR to `ova-conformance-adapter-X.Y.Z.jar`. The Dockerfile, CI and the conformance workflow stay untouched.
- **Adapter check inline in `release.json`:** the spec allows only `prepare` and the image test as scripts, so the `info` check is a short command in `checks` (runs the JAR, reads the JSON with Python).
- **Image test reuses CI's E2E run:** `scripts/release/test-image IMAGE VERSION COMMIT` starts `deploy/compose.test.yml` with exactly the image under test (migrate step, stub hosts, `mem_limit: 1g` come with the file), waits for `/livez` and `/readyz`, runs the `e2e` command of `.factory/setup.json` with `BASE_URL`, `IMAGE` and `GITHUB_SHA` = commit, prints the logs on failure and always tears the environment down. Modelled on off-catalogue's `scripts/release/test-image`.
- **SBOM:** `cyclonedx-maven-plugin` pinned in the parent's plugin management (JSON, runtime scope only), run by the component after the build for the server module.
- **Reproducibility:** `project.build.outputTimestamp` is already set; the second build skips tests and JaCoCo, as in off-catalogue.

## D) Dependencies
- `org.cyclonedx:cyclonedx-maven-plugin` 2.9.3 (build plugin, only run by the release): SBOM of the runnable JAR
- factory-pipelines v0.4.2 (reusable workflows, called by tag)

## E) Backend Needed?
No. Pipeline configuration and documentation only; no application code changes.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none new; `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` are already set up (prerequisites) and are named in `docs/operations.md` section 6
- **Feature flag:** none
- **Changed files under `.github/`:** new `.github/workflows/release.yml` (listed in the PR body)

## Decision Log
- **Decision:** publish names set by the component (`jar.asset`, an asset command) | **Alternative:** rename the shaded JARs in the POMs to `ova.jar` | **Trade-off:** no change to the Dockerfile, CI or the conformance workflow; the build directory keeps the Maven names (2026-12-10)
- **Decision:** adapter check as an inline command | **Alternative:** `scripts/release/check-adapter` | **Trade-off:** the spec limits release scripts to `prepare` and the image test; the inline command is short (2026-12-10)
- **Decision:** the image test does not install the modules first | **Alternative:** `./mvnw install -DskipTests` like off-catalogue | **Trade-off:** the E2E module depends on no other module of this project, so the reactor build of the E2E module alone is enough and faster (2026-12-10)
