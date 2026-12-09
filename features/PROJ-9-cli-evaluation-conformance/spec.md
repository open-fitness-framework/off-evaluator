# PROJ-9: CLI Evaluation and Conformance Adapter

**Status:** Planned
**Type:** Product
**Created:** 2026-12-09

## Dependencies
- PROJ-7 (evaluation of supplied requests): the evaluation, the definitions folder rules (AC-1 to AC-6, the built-in §7.3 plug-in), decision identity and time, the evaluation record and its JSON, `OVA_EVALUATOR_ID` and `OVA_EVALUATION_MAX_TOTAL_BYTES`
- PROJ-6 (resolvers): resolution from supplied files only, and the trust policy source that the CLI and the adapter fill with policy files instead of the store
- PROJ-2 (CI and test environment): the runnable JAR, the image and the GitHub Actions setup
- off-conformance 0.3.0.dev1: adapter protocol v1 (`docs/adapter-protocol.md`) and the class `core-evaluator`

## User Stories
- As a data consumer or a CI pipeline I want to evaluate a request from files on my machine, with the trust policies I choose, so that I get a decision without a running OVA, a database or network access.
- As a CI pipeline I want an opt-in exit code when the result is not FIT so that a build can stop on it without parsing JSON.
- As the OFF project I want the OVA to run off-conformance's `core-evaluator` cases through an adapter so that its conformance is checked on every change.
- As a maintainer I want to see disputed conformance cases apart from failures so that a specification dispute does not block the build.

## Out of Scope
- `ova policy` (import, validate, diff, publish): its own feature, PROJ-15.
- `ova build-and-evaluate` and request building (PROJ-11).
- Fetching from the OFC, mirrors or `id` locations in `ova evaluate` or the adapter: both use supplied files only.
- The conformance classes `core-verifier`, `core-validator` and `core-issuer`.
- Publishing the adapter JAR in a release (PROJ-10 decides); making the conformance workflow a required check (the human decides after the first run).
- Storing decisions or keeping a history.

## Acceptance Criteria

### `ova evaluate`
- [ ] AC-1: Given `ova evaluate --request <file> --policy <file> [--policy <file>]… [--file <file>]…`, then the request is the file's bytes exactly as read, the policy files are the authorized trust policies (the CLI's stand-in for the policy store), and the `--file`s are the supplied artifacts, matched by the SHA-256 the OVA computes (PROJ-6); no database is opened and no network connection is made.
- [ ] AC-2: Given a pinned artifact that is not among the supplied files, then it is missing, with the consequences off-core defines (`REPORT_UNAVAILABLE` for a report, an evaluation error for the profile); given a request that pins a trust policy which is not one of the `--policy` files (exact `id` and digest), then the decision has `POLICY_UNAVAILABLE`, as off-core decides for a policy that is not authorized.
- [ ] AC-3: Given a `--policy` file that cannot be read, is larger than 16 MiB, or that off-core does not accept as a `TrustPolicy`, then the command exits with code `2` and names the file and off-core's violation codes on stderr, before anything is evaluated.
- [ ] AC-4: Given `--definitions <dir>`, or else `OVA_DEFINITIONS_DIR`, then the supported definitions are read from that folder by PROJ-7's rules (AC-1 to AC-6 of PROJ-7, the built-in §7.3 plug-in included); a folder or file PROJ-7 would refuse makes the command exit with code `2`; with neither, no definitions are supported.
- [ ] AC-5: Given `OVA_EVALUATOR_ID` and `OVA_EVALUATION_MAX_TOTAL_BYTES`, then they apply as in PROJ-7, with the same defaults and the same checks (an invalid value: exit `2`).
- [ ] AC-6: Given no `--decided-at`, then `decidedAt` and the decision `id` follow PROJ-7 (AC-21, AC-23): the clock in whole seconds, the request's `evaluatedAt` within 60 seconds of skew, and a fresh `urn:uuid:`; an `evaluatedAt` more than 60 seconds in the future makes the command exit with code `2` and say to pass `--decided-at`. Given `--decided-at` with a timestamp as in §4.2, then `decidedAt` is exactly that value; an invalid value, or one earlier than the request's `evaluatedAt`, exits with code `2`.
- [ ] AC-7: Given the same request bytes, files, policies and settings, then `ova evaluate --json` gives the same `decision`, `request` and `record` as `POST /v1/evaluations` with the same files and the same policies stored for the caller's organisation, except the decision's `id` and `decidedAt` and `record.resolution` (in the CLI only `supplied` and, for the trust policy, `policy-store` are asked; the policy files stand in for the store).
- [ ] AC-8: Given `--json`, then stdout holds exactly one JSON object with the members `decision`, `request` and `record` as PROJ-7 defines them, followed by one line break.
- [ ] AC-9: Given no `--json`, then stdout holds a human-readable summary: the result (or "evaluation error" with the error codes), one line per requirement with its `id`, outcome and reasons, one line per report with its `id` and status (and reasons where it has them), and the limitations; no colour or symbol is needed to understand it.
- [ ] AC-10: Given any run, then results go to stdout and messages to stderr, and no file content, key material or policy content appears on stderr.
- [ ] AC-11: Given a decision was made, then the exit code is `0` whatever its result, also for an evaluation error; usage and input errors exit `2`; an internal error exits `1`.
- [ ] AC-12: Given `--fail-unless-fit` and a decision whose result is not FIT (including an evaluation error), then the decision is printed as usual and the exit code is `4`; with a FIT result the exit code is `0`.
- [ ] AC-13: Given `ova evaluate --help`, then it lists every option with one line each, the exit codes `0`, `1`, `2` and `4`, and one example; `ova --help` lists `evaluate` and the exit code `4`.
- [ ] AC-14: Given the image or the runnable JAR, then `ova evaluate` runs from both with files given by path (in the image, from a mounted folder).

### Conformance adapter
- [ ] AC-15: Given the module `off-evaluator-conformance-adapter`, then the build produces a runnable JAR of its own that implements off-conformance's adapter protocol v1 with exactly the commands `info --out <file>` and `evaluate --case <dir> --out <file>`; it opens no database, makes no network connection and reads no `OVA_*` setting.
- [ ] AC-16: Given `info --out <file>`, then the file holds, as JCS, `protocolVersion` `1`, `name` `off-evaluator`, `version` the OVA's version, `specVersion` `0.3-draft`, `classes` `["core-evaluator"]`, `supportedDefinitions` with exactly the §7.3 definition (`https://defs.example.org/off/attribute-completeness/1.0` at its PROJ-7 digest), `genericSupport` `case-declared` and `extensions` `[]`.
- [ ] AC-17: Given `evaluate --case <dir> --out <file>`, then the adapter reads only `inputs` of `case.json` and the files of the case's artifact index (`inputs.artifacts`, default `artifacts.json`), never `expected`; the request is `inputs.request`; the authorized trust policies are `inputs.authorizedTrustPolicies`, or the request's `trustPolicy` when it is absent; the supported definitions are `inputs.supportedDefinitions`, each "generic only" except the §7.3 definition, which uses the built-in plug-in.
- [ ] AC-18: Given a case, then every artifact the request pins (profile, trust policy, reports) is resolved only from the case's indexed files, as supplied files and, for the trust policy, only among the authorized policies; a missing or mismatching pinned artifact is part of the decision (as off-core decides), not an adapter error.
- [ ] AC-19: Given a case, then the evaluation is PROJ-7's with `OVA_EVALUATION_MAX_TOTAL_BYTES` at its default; the decision has `decidedAt` = the request's `evaluatedAt` when the request bytes are a JSON object with a valid timestamp there, otherwise `1970-01-01T00:00:00Z`; `id` = `urn:ova:decision:` followed by the SHA-256 of the request bytes in lowercase hex; `evaluator` = `https://open-fitness-framework.org/ova` with the OVA's version.
- [ ] AC-20: Given a decision, then the adapter writes the `FitnessDecision` alone (no request, no record) as JCS to `--out` and exits `0`, also for an evaluation error; stdout stays empty and diagnostics go to stderr.
- [ ] AC-21: Given invalid case content (no `case.json`, a missing `inputs` member, an input that is not in the artifact index, or an input file whose digest does not match the index), or invalid arguments, then the adapter exits `2`; given an internal error, it exits `3`; in neither case is a decision written.
- [ ] AC-22: Given the same case twice, then the two results are byte-identical.
- [ ] AC-23: Given the architecture tests, then the adapter module uses no class of the fetcher package, no `java.net` class and no database class.
- [ ] AC-24: Given the adapter's own tests, then they cover `info`, a FIT, a NOT_FIT and a NOT_ASSESSABLE case, `POLICY_UNAVAILABLE` for a policy that is not authorized, the §7.3 plug-in, a missing report, and each exit `2` case of AC-21, with sample cases in the case format whose reports are signed at test time with keys generated at test time; no JWS or private key is committed.

### Conformance run in CI
- [ ] AC-25: Given a pull request or a push to `main` that changes anything outside `docs/`, `features/` and Markdown files, then a workflow `conformance.yml` builds the adapter JAR, installs off-conformance `0.3.0.dev1` pinned by version, and runs `off-conformance run --class core-evaluator` against `java -jar <adapter JAR>` with `--report-dir`; the reports are uploaded as a workflow artifact.
- [ ] AC-26: Given the run, then the workflow fails when off-conformance exits with any code other than `0` (an active case failed, a harness failure, or a usage error); disputed cases run, are reported apart and do not fail it.
- [ ] AC-27: Given the run on the feature's pull request, then every active `core-evaluator` case of 0.3.0.dev1 that the adapter's `info` lets run passes, and the QA report lists every disputed and every skipped case with its reason (e.g. `evaluator-policy-not-authorized-001`, off-specification#35).
- [ ] AC-28: Given the workflow, then its actions are pinned by commit SHA, its permissions are read-only, and actionlint accepts it.

## Edge Cases
- EC-1: `ova evaluate` with a `--policy` file that the request does not pin → it is authorized but not used; the decision is as without it.
- EC-2: The same file is given twice as `--file` → used once (PROJ-6 lists the unused copy only if no pinned artifact uses it).
- EC-3: A `--file` larger than 16 MiB → listed as unused in `record.resolution` (PROJ-6), not an error.
- EC-4: `ova evaluate` with an `evaluatedAt` in the future but `--decided-at` given → evaluated with that `decidedAt` (AC-6).
- EC-5: The request file is not JSON → a decision with `INVALID_REQUEST` and exit `0` (exit `4` with `--fail-unless-fit`).
- EC-6: A case whose `inputs.authorizedTrustPolicies` is an empty array → no policy is authorized; the decision has `POLICY_UNAVAILABLE` (as in PROJ-7 for an organisation without versions).
- EC-7: A case declares definitions in `inputs.supportedDefinitions` that are not in its artifact index → invalid case content, exit `2`.
- EC-8: off-conformance skips a case for definition support (its `requiresDomainSupport` names a definition without a plug-in) → listed as skipped in the QA report, not a failure.

## Technical Requirements (optional)
- `ova evaluate` and the adapter use the same core evaluation as `POST /v1/evaluations` (PROJ-7), with a trust policy source filled from files (PROJ-6's interface) instead of the policy store.
- The adapter JAR is reproducible like the other JARs (`project.build.outputTimestamp`).
- The conformance workflow follows off-core's `conformance.yml` (Java 21, `uv` for off-conformance) and runs beside the delivery workflow; it is not added to the required checks in this feature.

## Open Questions
- [ ] _none_

## Product Decisions
- `ova policy` is split off into PROJ-15: it serves policy administrators and needs decisions of its own (publishing through the API or the database, importing from JWKS), while this feature serves evaluators, CI pipelines and conformance (2026-12-09).
- `ova evaluate` works from files only: the `--policy` files are the trust policies the user authorizes, and nothing is fetched or read from a database; the same request, files and settings give the same decision as the API (2026-12-09).
- A decision is a result: exit `0` for every decision, `2` for usage and input errors, `1` for internal errors, and an opt-in `--fail-unless-fit` (exit `4`) for pipelines that gate on FIT (2026-12-09).
- The conformance adapter is a runnable JAR of its own with protocol v1's `info` and `evaluate`, class `core-evaluator` only, deterministic `decidedAt`, `id` and `evaluator` as in off-core's adapter, and no settings, so its results depend only on the case (2026-12-09).
- The adapter uses the service's default total of 64 MiB per evaluation, so conformance is checked for the OVA as it is deployed by default (2026-12-09).
- off-conformance runs in a workflow of its own on every code change, pinned to 0.3.0.dev1; disputed cases do not fail it; whether it becomes a required check is decided after the first run (2026-12-09).
