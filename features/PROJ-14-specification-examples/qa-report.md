# QA Report: PROJ-14 Specification examples end to end (#60)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11 · **Commit:** the head of `factory/60` (see the pull request)

## Result
**Production-ready:** Yes, provided the first run of the workflow `examples` on the pull request is green. The factory's job container has no Docker daemon, so the example environment of off-catalogue could not be started here (spec: Out of Scope). The CI run on the pull request is the proof for AC-5 to AC-8 and for the real OFC.
- Acceptance criteria: 18 of 18 passed in the factory's tests; AC-5 to AC-8 statically checked, end to end only in CI
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

**How the run was tested without Docker:** the OVA from this branch (`ova migrate`, `ova serve` from the built JAR) on a local PostgreSQL (the embedded-postgres binaries), with the 12 definitions of off-specification `6caf96d` in `OVA_DEFINITIONS_DIR`. A throwaway local stand-in for the OFC (not committed) served the artifacts by digest and the report and profile listings, with the example reports signed by off-catalogue `v0.1.1`'s own loader code (`Examples.Report.sign()`, RFC 6979; every digest equal to the pinned one). `SpecificationExamplesE2eTest` ran against it exactly as the script runs it. Result: **14 of 14 calls reproduce the specification.** The stand-in is not the real OFC: listing details (paging, `href`) are only proven by the CI run.

## Acceptance Criteria
- ✅ AC-1: a policy pinned by a location id (`…/off/3.json`) is authorized when the organisation holds its digest; the decision's requirement results and limitations equal those for the document `id` (`EvaluationApiTest`, `StorePolicyAuthorityIntegrationTest`); with the real examples all six supplied decisions match (local run).
- ✅ AC-2: `record.trustPolicy` keeps the pinned `id` and digest with `authorized`, `retired` (only retired versions) or `not-in-store` (`StorePolicyAuthorityIntegrationTest`, `EvaluationApiTest`).
- ✅ AC-3: `ova evaluate --policy` authorizes a policy pinned by another id when its digest is a file's (`EvaluateCommandTest`, `OfflineEvaluationTest`); with the real examples all six documented requests evaluate as documented through `ova evaluate` (only the guides' tolerated first `limitations` line differs). The conformance adapter keeps the exact match (`OfflineEvaluationTest`).
- ✅ AC-4: bytes only another organisation holds give `POLICY_UNAVAILABLE` and `not-in-store` with the same error codes as an unknown digest, without `kind` and without the other organisation in the answer (`EvaluationApiTest`).
- ✅ AC-5: `.github/workflows/examples.yml`: pull requests with `paths-ignore` `docs/**`, `features/**`, `**/*.md`; pushes to `main`; `workflow_dispatch`; `timeout-minutes: 30`; `permissions: contents: read`; no publish step; not required. `actionlint` passes. The duration is shown by the first CI run.
- ✅ AC-6: the pins are in `.github/examples.env` only. The script checks `vendor/off-specification/SOURCE.md` first: with the real checkout it reads `6caf96d88144d33ad4200ed0685f06462a8c3778` and goes on; with a changed pin it stops before Docker is used: "off-catalogue v0.1.1 vendors the examples of off-specification commit 6caf96d…, the pins name 0000…; change the pins in .github/examples.env together" (tested here).
- ✅ AC-7: the script starts off-catalogue's `deploy/compose.examples.yml` with the pinned image on port 18080 (`OFC_EXAMPLES_PORT`, 8080 refused), waits for `loader`, and stops with its last 50 log lines unless it exited 0, before the OVA starts. Tested here up to the start (Docker replaced by a failing stand-in: the run stops with the log call and a summary line); the real start in CI.
- ✅ AC-8: `deploy/compose.examples.yml`: the image built from the checkout, PostgreSQL, `ova migrate`, `OVA_OFC_BASE_URL` at `ofc-examples.test` (on `OVA_FETCH_ALLOWED_HOSTS`), the 12 definitions mounted as `OVA_DEFINITIONS_DIR` (the script refuses any other count; 12 found in the real checkout). `docker compose config` passes. Gateway keys are made by the E2E test gateway at run time; nothing key-like is committed.
- ✅ AC-9: the three `trust-policy.json` are published with `ova:policy-admin`; status 201 (200 on a re-run), digest and `…/content` bytes equal, and equal to the digest every request of the example pins (local run).
- ✅ AC-10: the six supplied requests (exact bytes, `decidedAt` from the expected decision) answer 200 and differ from the expected decisions in no member except the allowed ones; `request.digest` equal, `request.id` the request's own `id` (local run; comparison unit tests).
- ✅ AC-11: Appendix A `limitations` equal; the guides have the same lines after the first (local run; unit tests).
- ✅ AC-12: every pinned artifact resolved, reports from `ofc`, the policy from `policy-store`, `trustPolicy.state` `authorized`, no report `not-checked` (local run).
- ✅ AC-13: the six builds with `subject`, `scope`, `purpose`, `evaluatedAt` and the policy's document `id` with the pinned digest reproduce the expected decisions except `id`, `evaluator`, `request`; the first `limitations` line is the discovery line for the asset (local run; unit tests).
- ✅ AC-14: built requests pin the same profile digest, policy digest and set of report digests; `record.discovery` has `profile.by` `purpose`, `pinned` as documented and `notYetValid` equal to the count from the OFC's own listing, 1 for the INSPIRE request of 23 March (local run).
- ✅ AC-15: both clinical-trial requests give `evaluationStatus` `error`, `result` `null`, exactly three `UNSUPPORTED_EXTENSION` errors, one per declared extension (each names `/requiredExtensions/<n>` and its URI), `record.reports` empty and nothing resolved (local run; also through `ova evaluate`).
- ✅ AC-16: the summary has 14 rows (example, call, expected, actual, pass/fail, differing pointers) and the run fails on any difference: with a tampered expected decision the two INSPIRE rows fail with `/limitations/2` and `/requirementResults/1/acceptedTrace/0/predicate`, and the test fails (local run).
- ✅ AC-17: `DecisionComparisonTest` (11 tests, in every `./mvnw verify`): a single trace entry, a missing or extra trace entry, an extra `limitations` line, an `errors` code, each with its pointer; every difference listed; the allowed differences of AC-10, AC-11 and AC-13 accepted.
- ✅ AC-18: `docs/operations.md`, section "Specification examples run (PROJ-14)": what it checks, where it runs, the pins, how to run it locally with Docker.

## Edge Cases
- ✅ EC-1: an OFC that does not become ready or a loader that does not exit 0 stops the run before any OVA call, with the last log lines and a summary line (script; tested with a failing Docker stand-in).
- ✅ EC-2: a second run against the same database (OVA restarted) publishes with 200 and reproduces 14 of 14 (local run).
- ✅ EC-3: the guides' first line ("…no discovery was performed by the evaluator.") is tolerated; in Appendix A any difference fails (unit test; the real guides show exactly this difference).
- ✅ EC-4: a pin that off-catalogue's vendored copy does not name stops the run at the start (tested).
- ✅ EC-5: retired-only bytes pinned by a location id give `POLICY_UNAVAILABLE` with `retired` (`EvaluationApiTest`, `StorePolicyAuthorityIntegrationTest`).
- ✅ EC-6: two organisations with the same policy bytes each evaluate with their own (`EvaluationApiTest`, `StorePolicyAuthorityIntegrationTest`).
- ✅ EC-7: trace entries are sorted by off-core and the built request's report digests are compared as a set; order of the listing does not matter.

## Measured Limits
- ⏳ AC-5: the run must end within 30 minutes; enforced by `timeout-minutes: 30`, measured by the first CI run (not measurable in the job container without Docker). The local run of the 14 calls took about 3 s; the time is dominated by building the image and starting the two environments.

## Bugs
- none

## Security
- No findings. The matching by digest is scoped to the caller's organisation (the store query takes the organisation), so a digest held only by another organisation is indistinguishable from an unknown one, and answers name only what the caller pinned. The conformance adapter keeps off-core's exact rule.
- The workflow has `permissions: {}` at the top and `contents: read` for the job, no `pull_request_target`, no secrets, no publish step; checkouts without persisted credentials. Both checked-out repositories are public and fixed by tag and commit; the image by tag as the spec pins it.
- No key, token or JWS is committed: gateway keys are generated by the E2E test gateway at run time; the specification's `TEST-ONLY` keys stay in the off-specification and off-catalogue checkouts. The compose file uses the existing test values of `deploy/test-secrets/`.

## Automated Tests
- Unit and integration: `./mvnw -B verify` green (core 302, server 289, conformance adapter 32, E2E module 11 unit tests). New: `StorePolicyAuthorityIntegrationTest.pinnedPolicyIsMatchedByDigestWithinTheOrganisation`, `OfflineEvaluationTest.aPolicyPinnedByALocationIsAuthorizedByTheDigestOfAFile`, `EvaluationApiTest.aPolicyPinnedByALocationIsMatchedByDigestWithinTheOrganisation`, `EvaluateCommandTest.aPolicyPinnedByALocationIsAuthorizedByTheDigestOfAPolicyFile`, `DecisionComparisonTest`.
- E2E: `SpecificationExamplesE2eTest` (only with `OVA_EXAMPLES_DIR`), run locally as described above; in CI through the workflow `examples`. The regular E2E run of `delivery` skips it.

## Screenshots
- none (no user interface)
