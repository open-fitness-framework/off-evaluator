# QA Report: PROJ-9 CLI Evaluation and Conformance Adapter (#32)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-10 · **Commit:** `a92ada5`

## Result
**Production-ready:** Yes
- Acceptance criteria: 28 of 28 passed (AC-27 by a local run of the workflow's script; its final proof is the PR's own `conformance` run)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
### `ova evaluate`
- ✅ AC-1: request bytes as read, `--policy` files as the authorized set, `--file`s matched by SHA-256. The record shows only the sources `supplied` and `policy-store`; no database, no fetcher (`EvaluateCommandTest.ac1Ac8FitAsJsonFromFilesOnly`).
- ✅ AC-2: a missing report gives `REPORT_UNAVAILABLE`, a missing profile gives `INVALID_PROFILE`, and a policy that is not among the files gives `POLICY_UNAVAILABLE`. Each exits `0`.
- ✅ AC-3: an unreadable, oversized (over 16 MiB) or invalid policy file exits `2`. The message names the file and off-core's codes (e.g. `INVALID_ENUM_VALUE, MISSING_MEMBER, UNKNOWN_MEMBER`), and nothing is evaluated.
- ✅ AC-4: definitions come from `--definitions`, else `OVA_DEFINITIONS_DIR`, else none (`unsupported`). A refused folder or file exits `2`.
- ✅ AC-5: `OVA_EVALUATOR_ID` and `OVA_EVALUATION_MAX_TOTAL_BYTES` are applied and checked as in PROJ-7; an invalid value exits `2`.
- ✅ AC-6: `decidedAt` follows the clock in whole seconds or the request's `evaluatedAt` within 60 s, with a fresh `urn:uuid:`. An `evaluatedAt` more than 60 s ahead exits `2` with "pass --decided-at". `--decided-at` is taken exactly; an invalid value or one earlier than `evaluatedAt` exits `2`.
- ✅ AC-7: `EvaluationApiTest.ac7TheCliGivesTheSameDecisionRequestAndRecordAsTheApi` covers an accepted, an untrusted and a missing report and an unused file. `decision` is equal without `id` and `decidedAt`, `request` is equal, and `record` is equal without `resolution`.
- ✅ AC-8: `--json` prints one object `{decision, request, record}` followed by one `\n` (checked with the runnable JAR too).
- ✅ AC-9: the summary has the result (or "evaluation error (codes)"), the requirements with outcome and reasons, the reports with status and reasons, and the limitations, as plain text.
- ✅ AC-10: results go to stdout and messages to stderr. Log lines of `ova evaluate` go to stderr. A test feeds marked file and policy content and checks that it does not reach stderr.
- ✅ AC-11: a decision (also an evaluation error) exits `0`, usage and input errors exit `2`, and an internal error (stdout fails) exits `1`.
- ✅ AC-12: `--fail-unless-fit` exits `4` for NOT_FIT, NOT_ASSESSABLE and evaluation errors (`POLICY_UNAVAILABLE`, `INVALID_REQUEST`), and `0` for FIT. The decision is printed in every case.
- ✅ AC-13: `ova evaluate --help` shows every option on one line, the exit codes 0, 1, 2 and 4, and an example. `ova --help` lists `evaluate` and exit code 4.
- ✅ AC-14: runs from the runnable JAR (manual run: summary, `--json`, exit 4, exit 2). The image starts the same JAR (`ENTRYPOINT java -jar /opt/ova/ova.jar`), so `docker run … evaluate` with a mounted folder uses this code. The job container has no Docker daemon, so the image was not started here.

### Conformance adapter
- ✅ AC-15: its own runnable JAR `off-evaluator-conformance-adapter-<version>-all.jar` with exactly `info` and `evaluate`. The database libraries are excluded, and an architecture test checks that it reads no environment variable. A child-process test shows that stdout stays empty.
- ✅ AC-16: the `info` bytes are compared exactly: protocolVersion 1, off-evaluator, Maven version, 0.3-draft, `[core-evaluator]`, the §7.3 definition at `9e2efca9…`, `case-declared`, `[]`.
- ✅ AC-17: only `inputs` and the index are read; the test cases carry an `expected` that is never read. Covered: the request, authorized policies or the request's `trustPolicy`, supported definitions with the plug-in (`INVALID_VALUE`), and an index at another path.
- ✅ AC-18: pinned artifacts come only from indexed files. Absent or changed indexed files, a missing report and an unauthorized policy all end up in the decision, not in an adapter error.
- ✅ AC-19: `decidedAt` is the request's `evaluatedAt`, else `1970-01-01T00:00:00Z`. `id` is `urn:ova:decision:<sha-256>` and `evaluator` is `https://open-fitness-framework.org/ova` with the version. The total is 64 MiB.
- ✅ AC-20: `--out` gets the `FitnessDecision` alone as JCS (checked byte for byte), exit `0` also for errors, and stdout stays empty.
- ✅ AC-21: exit `2` and no result for: no `case.json`, missing or wrong `inputs`, an input not in the index, a digest mismatch, a request or policy or definition not in the index, a bad `inputs.artifacts`, a symlinked `case.json` and invalid arguments. Exit `3` for an internal error (`--out` not writable).
- ✅ AC-22: the same case run twice gives byte-identical results.
- ✅ AC-23: `ArchitectureTest` in the adapter finds no dependency on `…evaluator.fetch`, `…db`, `…policy`, `java.net`, `javax.net`, `java.sql`, JDBI, PostgreSQL, Flyway or Hikari.
- ✅ AC-24: `AdapterTest` covers `info`, FIT, NOT_FIT, NOT_ASSESSABLE, `POLICY_UNAVAILABLE`, the §7.3 plug-in, a missing report and every exit-2 case. Sample cases are written at test time, and reports are signed with keys generated at test time. No JWS or private key is committed (the copied Appendix A trust policy holds public keys only).

### Conformance run in CI
- ✅ AC-25: `conformance.yml` runs on pull requests and pushes to `main` except for changes only to `docs/**`, `features/**` and `**/*.md`. It builds the adapter JAR, downloads off-conformance `0.3.0.dev1` (checked against SHA256SUMS and its attestation), runs `--class core-evaluator --report-dir` and uploads the reports.
- ✅ AC-26: the workflow fails on any exit code of off-conformance other than `0` (`set -o pipefail`). Disputed cases run, are reported apart and do not change that exit code.
- ✅ AC-27 (local run of `.github/scripts/run-conformance` against the JAR of this commit; the PR's own `conformance` run is the final proof): **78 active cases passed, 0 failed, 0 harness failures, 0 skipped**.
  - **Disputed** (all passed; they do not count): `evaluator-policy-not-authorized-001`, `evaluator-profile-allowed-issuers-001` and `evaluator-purpose-mismatch-001`, each pending off-specification#35.
  - **Skipped:** none. `info` declares the §7.3 definition, the only `requiresDomainSupport` (in `evaluator-e2e-appendix-a-request-001`), and `genericSupport: case-declared` covers every other definition.
  - **Withdrawn:** `evaluator-report-digest-mismatch-001` (no replacement; not run).
- ✅ AC-28: the actions are pinned by commit SHA (the same pins as off-core), with `permissions: {}` and only `contents: read` for the job. actionlint accepts it.

## Edge Cases
- ✅ EC-1: a policy file the request does not pin leaves the decision and record unchanged.
- ✅ EC-2: the same `--file` given twice is used once and not listed as unused.
- ✅ EC-3: a `--file` over 16 MiB is listed in `unusedFiles` with its size; this is not an error.
- ✅ EC-4: an `evaluatedAt` in the future with `--decided-at` is evaluated with that `decidedAt`.
- ✅ EC-5: a request that is not JSON gives `INVALID_REQUEST` with `request: null` and exit `0`, or `4` with `--fail-unless-fit`.
- ✅ EC-6: an empty `authorizedTrustPolicies` gives `POLICY_UNAVAILABLE`.
- ✅ EC-7: a `supportedDefinitions` entry that is not in the index exits `2`.
- ✅ EC-8: no case was skipped for definition support in 0.3.0.dev1. Such a skip would be listed under "Skipped" in the runner's report and does not fail the workflow.

## Bugs
- None open. Found and fixed: the PR's Java 25 check failed because Error Prone on Java 25 flags the adapter class name `Info` (clash with `java.lang.ProcessHandle.Info`); it is now `AdapterInfo`. Also found and fixed while building: the decision's `request` must equal the case's `inputs.request` (the index `id`), while PROJ-7 pins the request by its own `id`. Eight end-to-end cases failed until the adapter passed the index `id` (see design.md, Implementation).

## Security
- No file content, policy content or key material on stderr. Messages name files and off-core codes only, and internal errors name only the exception class.
- The adapter reads indexed files only through off-core's `LocalDirectoryResolver`, which keeps paths inside the case directory. A symlinked `case.json` that points outside is refused.
- No network: `ova evaluate` and the adapter build the resolver without network sources (no fetcher object; `HostResolver.NONE`). There is no database and no setting from the request.
- No key, JWS or token is committed. Keys are generated in the tests.

## Automated Tests
- `./mvnw -B spotless:check` green. `./mvnw -B verify` green on Java 21 and on Java 25 (Temurin 25.0.5.1): core 241, server 190, adapter 32 tests, and the coverage gates of all three modules are met.
- actionlint, hadolint and compose config are green.
- off-conformance 0.3.0.dev1 `--class core-evaluator`: exit `0` (see AC-27).
- Reproducibility: two builds of the adapter JAR give the same SHA-256.

## Screenshots
None (a command-line feature without UI).
