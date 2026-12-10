# QA Report: PROJ-10 Release (#39)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-10 · **Commit:** branch `factory/39`, rebased onto `main` at `8058288` (the spec revision for AC-7)

## Result
**Production-ready:** Yes. Everything a dry run can show is configured and checked locally; the PR's dry run (AC-5) is the CI test environment, and the tag behaviour (AC-11, AC-12, AC-13) is shown by the human steps after the merge (AC-18).
- Acceptance criteria: 18 of 18 configured as specified; AC-5, AC-6, AC-9, AC-10 are confirmed by the release dry run on the pull request, AC-11/12/13 after the merge
- Bugs: Critical 0 · High 1 (fixed) · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `release.yml` differs from factory-pipelines v0.4.2 `templates/java-release.yml` only in English comments and the added trigger path `scripts/release/**`; calls at `@v0.4.2`, App secrets passed by name; actionlint clean.
- ✅ AC-2: `.factory/release.json` validates against the v0.4.2 `release.schema.json`; name, Java 21/25, module JARs, `ova-{version}.jar` with probe and SBOM, image for both platforms with its test, adapter asset, no `central`.
- ✅ AC-3: `scripts/release/prepare` is `templates/java-release-prepare.sh` of v0.4.2 (only comments translated).
- ✅ AC-4: `CHANGELOG.md` follows Keep a Changelog with an English `## [Unreleased]` section.
- ✅ AC-5: stage 1 commands of the component (release.py v0.4.2) passed locally in the earlier build round: versions, `build.verify`, probe `ova 0.1.0`, adapter info check, byte-identical JARs; the PR's dry run on Java 21 and 25 confirms it in CI.
- ✅ AC-6: `scripts/release/test-image` starts `deploy/compose.test.yml` with the given image and runs the E2E module; Trivy is the component's (critical with fix stops).
- ✅ AC-7: probe `--version` expects `^ova {version}$`; the SBOM comes from the CycloneDX plugin and is published and attested under the component's name `ova-{version}.cdx.json`, as the revised spec asks.
- ✅ AC-8: the adapter JAR is copied to `ova-conformance-adapter-{version}.jar`; a stage 1 check runs `info --out` and asserts `version` and `protocolVersion` 1.
- ✅ AC-9: `SHA256SUMS`, digest, tags `X.Y.Z`/`X.Y` without `latest` and the OCI labels come from the component; confirmed in the dry run.
- ✅ AC-10: image built once for `linux/amd64` and `linux/arm64` in stage 1 by the component; nothing rebuilt after the approval.
- ✅ AC-11: `image.rehearsal` is unset, so the component's default `…/off-evaluator-rehearsal` applies.
- ✅ AC-12: environment `release` not overridden; `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY` passed by name.
- ✅ AC-13: inputs `dry-run` (default true) and `version` passed exactly as in the template.
- ✅ AC-14: section 10 holds the release runbook with fix forward.
- ✅ AC-15: the notes carry the component's verify commands with `--signer-repo` and the image digest (component behaviour, described in the runbook).
- ✅ AC-16: sections 2 and 8 name the release workflow and the published files, including the SBOM `ova-X.Y.Z.cdx.json`.
- ✅ AC-17: the erasure runbook uses `java -jar ova-X.Y.Z.jar`.
- ✅ AC-18: section 11 lists the human steps after the merge as unticked items with what to check.

## Edge Cases
- ✅ EC-1, EC-2: covered by the runbook (re-run failed jobs or a new rc tag; fix forward, tags never moved).
- ✅ EC-3: `prepare` (the template) stops without changes when `## [Unreleased]` is empty.
- ✅ EC-4: the arm64 build runs in stage 1 before the approval; the image test runs on the runner's platform (component behaviour).
- ✅ EC-5: `release.yml` uses v0.4.2 independently of `delivery.yml`.

## Bugs
- **B-1 (High for the release, fixed):** the first dry run on the PR failed twice in the image test: `PolicyApiE2eTest.errorAnswers` got "HTTP/1.1 header parser received no bytes" for the 16 MiB + 1 byte policy. The server rejects that body by its `Content-Length` without reading it and closes; the test client was still uploading, so the connection reset could swallow the 413. The same race made `SignedInApiTest.ac27And28…` fail now and then. Fix in the test clients only (`E2eClient`, `ApiHarness`): bodies above 1 MiB are sent with `Expect: 100-continue`, so the 413 arrives before the upload. The server's behaviour is unchanged. After the fix the test passed in 4 of 4 repeated runs and in the full `./mvnw verify`; the release dry run confirms it in CI.

## Security
- No secret, key or token in the repository; App secrets are passed by name only. The publish stage needs the human approval on `release`. Gitleaks clean.

## Automated Tests
- `spotless:check`, `./mvnw -B verify` (190+ tests, coverage), schema check of `.factory/release.json`, actionlint: green.

## Screenshots
- none (no visible UI).
