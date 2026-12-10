# PROJ-10: Release

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-10

## Dependencies
- PROJ-2 (CI and test environment): the image, `deploy/compose.test.yml` and the E2E run
- PROJ-3 (health check): the image the release tests is the complete service
- PROJ-9 (CLI evaluation and conformance adapter): the runnable JAR's `--version` and the conformance adapter JAR
- factory-pipelines v0.4.2: the Java release component (`java-release/README.md`, `templates/java-release.yml`, `schema/release.schema.json`, `templates/java-release-prepare.sh`)

## Prerequisites (human)
- [x] The GitHub environment `release` exists with a required reviewer, and its "Deployment branches and tags" allow only tags `v*`
- [x] A tag ruleset on `refs/tags/v*` with "Restrict updates" and "Restrict deletions" and no bypass
- [x] The GitHub App secrets `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` are available to this repository (repository or organisation secrets, not environment secrets)

## User Stories
- As a maintainer I want to release the OVA with one tag and one approval so that the image, the runnable JAR and the conformance adapter are published together, tested, scanned and with checksums.
- As the combined deployment I want an image for `linux/amd64` and `linux/arm64`, tagged `X.Y.Z` and `X.Y`, so that I pin a version and get its patches deliberately.
- As someone running off-conformance I want the adapter JAR of each release so that I can check a released OVA without building it.
- As a maintainer I want a publish rehearsal before the first real tag so that the environment, secrets and registry rights are proven before 0.1.0.

## Out of Scope
- Publishing modules to Maven Central (nothing embeds the OVA); signing keys and a Central Portal token.
- Moving `delivery.yml` and the delivery schema to factory-pipelines v0.4.2 (pull request #35).
- Pushing the rehearsal tag, approving it, preparing and tagging 0.1.0, and making the GHCR package public: human steps after the merge (in `docs/operations.md`, AC-18).
- Release scripts of the project's own beyond the component's `prepare` template; deploying the OVA anywhere.

## Acceptance Criteria

### Workflow and configuration
- [ ] AC-1: Given `.github/workflows/release.yml`, then it is the component's `templates/java-release.yml` of factory-pipelines v0.4.2, calling its workflows at `@v0.4.2`, started by any tag, by "Run workflow" (dry run by default) and by pull requests that change the template's paths (the release workflow, `.factory/release.json`, a `pom.xml`, `.mvn/**`, the `Dockerfile`, `.dockerignore`, `CHANGELOG.md`) plus `scripts/release/**`, the one addition to the template; it passes the GitHub App secrets by name, not with `secrets: inherit`, and actionlint accepts it.
- [ ] AC-2: Given `.factory/release.json`, then it is valid against the component's schema of v0.4.2 and sets: `name` `off-evaluator`; `java` `["21", "25"]`; the module JARs whose `Implementation-Version` the component checks; the runnable JAR with asset `ova-{version}.jar`, its probe and its SBOM; the image `ghcr.io/open-fitness-framework/off-evaluator` for `linux/amd64` and `linux/arm64` with its test (AC-6); the conformance adapter JAR as an extra asset (AC-8); no `central` section.
- [ ] AC-3: Given `scripts/release/prepare`, then it is the component's `templates/java-release-prepare.sh` of v0.4.2: `scripts/release/prepare X.Y.Z` turns `## [Unreleased]` into `## [X.Y.Z] - <date>`, sets every POM to `X.Y.Z` and `project.build.outputTimestamp` to the date, and stops without changes when there is nothing to release.
- [ ] AC-4: Given `CHANGELOG.md`, then it follows Keep a Changelog with a `## [Unreleased]` section that lists, in English, what users get from the features merged by then (one line per feature or change, no internal IDs needed), so that the component can take the notes of 0.1.0 from it.

### What a release builds and checks (verified in the dry run)
- [ ] AC-5: Given a dry run on the feature's pull request, then stage 1 passes on Java 21 and 25: versions in POMs and JARs, `build.verify`, the probes, reproducible JARs (two builds give byte-identical JARs), and the files of the GitHub Release; the run summary shows the notes preview taken from `CHANGELOG.md`.
- [ ] AC-6: Given the image built in stage 1, then the component's image test runs the same E2E tests as the delivery pipeline against exactly this image in `deploy/compose.test.yml` (with its migrate step, stub hosts and `mem_limit: 1g`) and fails the release if any fails; Trivy stops the release for a critical finding with a fix.
- [ ] AC-7: Given the runnable JAR, then `java -jar ova-{version}.jar --version` exits `0` and prints `ova {version}` as its first line; the JAR has an SBOM, published and attested as `ova-{version}.cdx.json` (the component's name for it).
- [ ] AC-8: Given the conformance adapter, then its runnable JAR is published as `ova-conformance-adapter-{version}.jar`, and a check in stage 1 runs `info --out <file>` with it and finds `version` equal to the release version and `protocolVersion` `1`.
- [ ] AC-9: Given the files of a release, then `SHA256SUMS` lists every published file (both JARs, the SBOMs and any other asset) with its SHA-256, and the image is published by digest with the tags `X.Y.Z` and `X.Y`, never `latest`, with the labels `org.opencontainers.image.version`, `revision` and `source`.
- [ ] AC-10: Given the image, then it is built once for `linux/amd64` and `linux/arm64`, and the published digest is the one stage 1 tested; nothing is built again after the approval.

### Behaviour on tags (set up here, shown by the rehearsal, AC-18)
- [ ] AC-11: Given `.factory/release.json`, then `image.rehearsal` is unset or `ghcr.io/open-fitness-framework/off-evaluator-rehearsal`, so a tag `vX.Y.Z-rc.N` publishes the image only there and the GitHub Release as a pre-release (the component's rehearsal mode).
- [ ] AC-12: Given `release.yml` and `.factory/release.json`, then the publish stage runs in the environment `release` (the component's default, not overridden) and receives `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY`, so that after a tag `vX.Y.Z` and the approval the next-SNAPSHOT pull request is opened with the GitHub App and its checks run.
- [ ] AC-13: Given `release.yml`, then "Run workflow" has the inputs `dry-run` (default on) and `version` and passes them to the component as the template does, so that with `dry-run` off a run that is not for a tag `vX.Y.Z` on `main` stops in the component's first job; the run itself is a human step after the merge (AC-18), because GitHub offers "Run workflow" only once the workflow is on the default branch.

### Documentation
- [ ] AC-14: Given `docs/operations.md`, section 10, then the release runbook replaces "Delivery: none yet": prepare (`scripts/release/prepare X.Y.Z` in a pull request), tag on the merge commit, approve in `release`, merge the next-SNAPSHOT pull request; what to do when a step fails (before the approval: fix on `main` and release the next patch version; after it: "Re-run failed jobs" in the same run while its artifacts live; never move or delete a tag, never push an image by hand).
- [ ] AC-15: Given the GitHub Release notes, then they carry the component's verify commands (checksums, `gh attestation verify` with `--signer-repo` for factory-pipelines) and name the image by digest.
- [ ] AC-16: Given `docs/operations.md`, section 2 and the delivery row of section 8, then they name the release workflow and the published files (`ova-X.Y.Z.jar`, `ova-conformance-adapter-X.Y.Z.jar`, SBOMs, `SHA256SUMS`) instead of the build names.
- [ ] AC-17: Given the runbook for erasure (section 10), then its JAR example uses `java -jar ova-X.Y.Z.jar` instead of `off-evaluator-server-X.Y.Z-all.jar`.
- [ ] AC-18: Given `docs/operations.md`, section 11, then it lists the human steps after the merge as unticked items, each with what to check:
  - "Run workflow" on `main` with `dry-run` off: the run stops in its first job before anything is built;
  - rehearsal: tag `v0.1.0-rc.1` on `main` and approve it; the image appears under `…/off-evaluator-rehearsal` for both platforms, a pre-release GitHub Release has both JARs, the SBOMs and `SHA256SUMS`, `gh attestation verify` succeeds for the image and the JARs, and the SNAPSHOT change is computed;
  - first release: `scripts/release/prepare 0.1.0` in a pull request, merge, tag `v0.1.0`, approve; it publishes in one run (the PRD's success criterion);
  - after it: make the GHCR package public, merge the next-SNAPSHOT pull request, and pull `ghcr.io/open-fitness-framework/off-evaluator:0.1.0` anonymously for both platforms.

## Edge Cases
- EC-1: The rehearsal fails after the approval (e.g. a missing secret) → fixed by the human; then "Re-run failed jobs" or a new `v0.1.0-rc.2`; `v0.1.0-rc.1` is never moved.
- EC-2: A release fails before the approval (a test, Trivy) → nothing is published; the fix goes to `main` and the next patch version is released (fix forward).
- EC-3: `CHANGELOG.md` has no `## [Unreleased]` content when `prepare` runs → it stops without changes.
- EC-4: The arm64 image build is slow under emulation → it still runs in stage 1 before the approval; the image test runs on the runner's platform.
- EC-5: Pull request #35 is not merged yet when this feature is built → `release.yml` uses v0.4.2 regardless; the delivery workflow follows with #35.

## Technical Requirements (optional)
- No release logic in the repository beyond the component's templates; the image test is a script under `scripts/release/` that starts the compose test environment with the given image and runs the E2E module, as off-catalogue's `scripts/release/test-image` does.
- The version stays `0.1.0-SNAPSHOT` in this feature; `prepare` sets `0.1.0` later.
- No secret, key or token in the repository.

## Open Questions
- [ ] _none_

## Product Decisions
- Release targets: the image for two platforms, `ova-X.Y.Z.jar` with SBOM, `ova-conformance-adapter-X.Y.Z.jar` (as off-core publishes its adapter), `SHA256SUMS` and attestations; no Maven Central (2026-12-10).
- factory-pipelines v0.4.2 for the release, which has the fixes from factory-pipelines#9; the delivery workflow moves to v0.4.2 in #35 (2026-12-10).
- The release image is tested with the same E2E suite as CI before the approval, so a release never publishes an image the tests did not see (2026-12-10).
- A platform spec: the release environment, the tag ruleset and the App secrets are human prerequisites; the factory verifies everything a dry run can show; the rehearsal on `v0.1.0-rc.1`, the first release and making the package public are human steps after the merge, listed in `docs/operations.md` with what to check (2026-12-10).
- Fix forward: tags are never moved or deleted; a failure before the approval is fixed in the next patch version (2026-12-10).
- "Run workflow" with `dry-run` off is tried after the merge (AC-18), not on the feature's branch: GitHub offers "Run workflow" only for a workflow on the default branch (pre-check, 2026-12-10).
- The JAR's SBOM keeps the component's name `ova-X.Y.Z.cdx.json` (the asset name without `.jar`), as off-catalogue publishes `ofc-X.Y.Z.cdx.json`; it is attested under that name, and a second copy as `….jar.cdx.json` would put the same SBOM twice in the release (factory question on #39, 2026-12-10).
