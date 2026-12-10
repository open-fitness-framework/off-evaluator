# Design: PROJ-9 CLI Evaluation and Conformance Adapter

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP, no command line)
+-- evaluate
|   +-- Decision ids            new: where a decision's id comes from: a fresh urn:uuid (serve, CLI)
|   |                           or urn:ova:decision:<SHA-256 of the request bytes> (adapter)
|   +-- Policy files            new: the authorized trust policies given as files instead of the
|   |                           store; answers "which policies are authorized" and "bytes of a
|   |                           pinned policy" (only for an authorized id and digest)
|   +-- Offline evaluation      new: builds PROJ-7's evaluation service with PROJ-6's resolver
|   |                           limited to supplied files and the policy files (no OFC, mirror,
|   |                           id location or cache source, so the fetcher is never created)
|   +-- Evaluation service      PROJ-7, unchanged rules; takes the decision ids from outside and
|                               can run without a byte budget (one evaluation per process)

off-evaluator-server
+-- cli/ova evaluate            new: options --request, --policy…, --file…, --definitions,
|   |                           --decided-at, --json, --fail-unless-fit; reads OVA_DEFINITIONS_DIR,
|   |                           OVA_EVALUATOR_ID, OVA_EVALUATION_MAX_TOTAL_BYTES (and OVA_VERSION
|   |                           for the evaluator version, as serve)
|   +-- Policy file reader      each --policy file: at most 16 MiB, off-core's TrustPolicy check;
|   |                           a failure names the file and off-core's violation codes (exit 2)
|   +-- Summary                 the human-readable text of a decision (AC-9)
|   +-- JSON                    the {decision, request, record} answer of POST /v1/evaluations,
|                               written by the same code as the API
+-- cli/Ova                     lists evaluate and exit code 4; log lines go to stderr for evaluate

off-evaluator-conformance-adapter (new code; its own runnable JAR)
+-- Main / Adapter              protocol v1: exactly info --out and evaluate --case --out;
|                               exit 0 / 2 / 3; stdout stays empty
+-- Info                        protocolVersion 1, name off-evaluator, version, specVersion,
|                               classes [core-evaluator], the §7.3 plug-in definition,
|                               genericSupport case-declared, extensions []
+-- Case directory              case.json "inputs" only, the artifact index (inputs.artifacts),
|                               read through off-core's local directory resolver (confined paths)
+-- Evaluate case               request, authorized policies, supported definitions from the
                                case; every indexed file as a supplied file; deterministic
                                decidedAt, id and evaluator; the FitnessDecision as JCS to --out

.github/workflows/conformance.yml  new: builds the adapter JAR, installs off-conformance 0.3.0.dev1
                                   (release archive checked against SHA256SUMS
|                                  and its build provenance attestation), runs
                                   --class core-evaluator, uploads the reports
```

## B) Data Model
Nothing is stored; no database is opened. In memory for one run:

- **Policy files:** per authorized policy its reference (the policy's `id` and the SHA-256 of the file's bytes) and the exact bytes. In the CLI every `--policy` file is checked by off-core before anything is evaluated. In the adapter the references come from `inputs.authorizedTrustPolicies` (or the request's `trustPolicy`), the bytes from the case's index.
- **Supplied files:** the bytes of every `--file` (CLI) or of every file the case's index lists (adapter), matched by the SHA-256 the OVA computes (PROJ-6), at most 16 MiB each to be used.
- **Supported definitions:** CLI: the folder of `--definitions` or `OVA_DEFINITIONS_DIR`, read by PROJ-7's folder rules. Adapter: `inputs.supportedDefinitions`, each "generic only" except the §7.3 definition, which gets the built-in plug-in.
- **Output:** CLI: `{decision, request, record}` (as the API) or the summary text. Adapter: the `FitnessDecision` alone, JCS, written to `--out`.

## C) Technical Decisions
- **One evaluation for API, CLI and adapter:** the CLI and the adapter call PROJ-7's evaluation service, with a resolver that only knows supplied files and the policy files. So the same request, files and policies give the same decision as `POST /v1/evaluations`; only the decision `id`, `decidedAt` and the sources listed in `record.resolution` differ (AC-7).
- **The adapter stays clear of network and database code:** the core offers one offline entry point that builds the resolver without network sources. The adapter's own classes reference no fetcher, `java.net` or database class; an architecture test checks this (AC-23). The database libraries are left out of the adapter JAR.
- **Policy files stand in for the store:** "authorized" means exactly the given policies (id and digest). A pinned policy that is not one of them gives `POLICY_UNAVAILABLE`, decided by off-core as for the API. With no authorized policy at all (an empty `authorizedTrustPolicies`) the placeholder of PROJ-7 is authorized, so the result is again off-core's `POLICY_UNAVAILABLE` (EC-6). The record shows the pinned policy as `authorized` or `not-in-store`.
- **Adapter inputs versus pinned artifacts:** the request, every listed authorized policy and every listed supported definition are inputs: they must be in the index with matching bytes, otherwise exit `2` (AC-21, EC-7). Everything the request pins is resolved like supplied files, so a missing or mismatching one is part of the decision. The default authorized policy (the request's `trustPolicy`) is only used when its bytes are in the index; otherwise off-core decides `POLICY_UNAVAILABLE`.
- **Deterministic adapter results:** `decidedAt` is the request's `evaluatedAt` when the bytes are a JSON object with a valid timestamp there, else `1970-01-01T00:00:00Z`; `id` is `urn:ova:decision:` plus the request digest; `evaluator` is `https://open-fitness-framework.org/ova` with the Maven project version. Nothing else varies, so two runs give the same bytes (AC-22).
- **Settings in the CLI:** only the three settings it uses are read and checked as in PROJ-7: `OVA_EVALUATOR_ID` (absolute URI), `OVA_EVALUATION_MAX_TOTAL_BYTES` (whole number, 16 MiB to 256 MiB), `OVA_DEFINITIONS_DIR` (`--definitions` wins). The body and memory settings of the server do not apply: the CLI has no body and runs one evaluation. The evaluator version is `OVA_VERSION`, as in `ova serve` (the image sets it).
- **Exit codes:** CLI `0` for every decision, `2` for usage and input errors (unreadable file, invalid policy file, bad setting, refused definitions folder, `--decided-at` invalid or before `evaluatedAt`, `evaluatedAt` too far in the future), `1` for internal errors, `4` with `--fail-unless-fit` when the result is not FIT. Adapter `0`, `2`, `3` as off-conformance's protocol says.
- **stdout is for results only:** the CLI's log lines (e.g. of the resolver) go to stderr; they never contain file content, policies or keys. The adapter has no logging provider and silences SLF4J's notice.
- **The conformance workflow follows off-core's:** Java 21, `uv` for off-conformance, the release archive of 0.3.0.dev1 downloaded with `gh`, checked against the release's `SHA256SUMS` and its build provenance attestation (as off-core does), `off-conformance run --class core-evaluator --adapter "java -jar <JAR>" --report-dir …`, reports uploaded even when the run fails. Its exit code decides; disputed cases never change it. Actions pinned by commit SHA, `permissions: contents: read`. Not a required check.

## D) Dependencies
- No new libraries. The adapter module uses `off-evaluator-core`, off-core and picocli, which the project already has.
- CI only: off-conformance 0.3.0.dev1 (Python, through `uv`), as in off-core.

## E) Backend Needed?
No server part: a command of the existing `ova` CLI and a separate runnable JAR, both without database and network.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none.
- **New secrets:** none.
- **Settings:** none new; `ova evaluate` reads `OVA_DEFINITIONS_DIR`, `OVA_EVALUATOR_ID` and `OVA_EVALUATION_MAX_TOTAL_BYTES` (and `OVA_VERSION`), documented in its help.
- **CI:** a new workflow `conformance.yml` beside `delivery.yml`; it builds and tests only, nothing is published.
- **Feature flag:** none.

## Decision Log
- **Decision:** CLI and adapter run PROJ-7's evaluation service through a core offline entry point | **Alternative:** call off-core's evaluator directly as off-core's adapter does | **Trade-off:** the OVA's own resolution and decision rules are what conformance checks, at the cost of a small core addition (2026-12-10)
- **Decision:** every indexed file of a case is a supplied file | **Alternative:** resolve pinned artifacts from the index by `id` | **Trade-off:** same behaviour as the API with files matched by digest; an artifact pinned with another digest is missing instead of mismatching (2026-12-10)
- **Decision:** listed authorized policies must be in the index (exit `2`) | **Alternative:** treat them as unavailable in the decision | **Trade-off:** follows the protocol's rule that every `inputs` reference is in the index, as off-core's adapter does (2026-12-10)
- **Decision:** the adapter version is the Maven project version, written into a resource at build time | **Alternative:** the JAR manifest | **Trade-off:** also works in tests run from classes (2026-12-10)
- **Decision:** off-conformance archive checked by `SHA256SUMS` and attestation, as in off-core | **Alternative:** checksum only | **Trade-off:** a tampered release asset is caught as well; needs `gh` signed in with the workflow's read-only token (2026-12-10)

## Implementation
- **Core:** `DecisionIds` (random `urn:uuid:` or `urn:ova:decision:<request digest>`), `PolicyFiles` (authorized policies from files, also the check of a policy file with off-core's violation codes), `OfflineEvaluation` (PROJ-7's service with a resolver without network sources; `HostResolver.NONE` so no host is ever resolved) and `SupportedSet.of` (a supported set from given definitions, the §7.3 plug-in included). `EvaluationService` runs without a byte budget for one evaluation per process.
- **Deviation:** `EvaluationInput` got an optional `requestId`. off-conformance requires the decision's `request` to equal the case's `inputs.request`, whose `id` is the artifact index entry, not the request's own `id`; PROJ-7 pins the request by its own `id`. The adapter passes the index `id`; the API and the CLI are unchanged. Without it, 8 active cases (the end-to-end examples) failed.
- **`ova evaluate`:** `EvaluateCommand` and `DecisionSummary` in the server's `cli` package; the JSON is written by the API's `EvaluationJson`. `PROJ-7`'s settings checks were split so the CLI reads only `OVA_EVALUATOR_ID`, `OVA_EVALUATION_MAX_TOTAL_BYTES` and `OVA_DEFINITIONS_DIR`; the evaluator version is `OVA_VERSION` (else `unknown`), as in `ova serve`. For `ova evaluate` the log lines go to stderr (`ova.log.target`).
- **Adapter:** `Main`, `Adapter`, `AdapterInfo`, `CaseDirectory`, `CaseEvaluation`; version from a resource filtered with the Maven project version; database libraries excluded from its dependencies; the JAR is reproducible (two builds, same SHA-256).
- **CI:** `.github/workflows/conformance.yml` and `.github/scripts/run-conformance` (as in off-core, plus `--class core-evaluator`). Run locally against 0.3.0.dev1: 78 active cases passed, 0 failed, 0 skipped, 3 disputed passed, 1 withdrawn.
