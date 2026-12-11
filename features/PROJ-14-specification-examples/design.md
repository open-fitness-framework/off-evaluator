# Design: PROJ-14 Specification examples end to end

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- evaluate
    +-- Store policy authority         changed: the pinned policy's state is found by its digest within
    |                                  the caller's organisation, whatever the pinned id (AC-1, AC-2,
    |                                  AC-4, EC-5, EC-6)
    +-- Policy files                   extended: a "by digest" variant for `ova evaluate --policy`
    |                                  (AC-3); the conformance adapter and build-and-evaluate keep the
    |                                  exact id-and-digest match
    +-- Evaluation service             extended: when the pinned policy is authorized, its reference as
                                       pinned joins the set off-core authorizes for this one evaluation
                                       (AC-1)

off-evaluator-server
+-- cli/Evaluate command               uses the "by digest" policy files (AC-3)

off-evaluator-e2e (test code only, not published)
+-- Decision comparison                new: every differing JSON pointer between an expected and an
|                                      actual decision, with the allowed differences of supplied and
|                                      built requests and the two limitations rules (AC-10, AC-11,
|                                      AC-13, AC-16, AC-17); unit tests run in every build
+-- Specification examples run         new: publishes the three policies, posts the six requests,
                                       builds the six, posts the two clinical-trial requests, writes
                                       the job summary table and fails on any difference (AC-9 to
                                       AC-16); only runs when the examples folder is given

.github
+-- examples.env                       new: the three pins in one place (AC-6)
+-- scripts/run-examples               new: checks out both pins, checks SOURCE.md, starts the example
|                                      OFC and waits for its loader, builds and starts the OVA, runs the
|                                      run above, tears everything down; also the local entry point
+-- workflows/examples.yml             new: the non-required workflow (AC-5)

deploy/compose.examples.yml            new: the OVA image from the pull request, PostgreSQL and
                                       `ova migrate`, wired to the example OFC on the runner (AC-8)
docs/operations.md                     new section "Specification examples run" (AC-18)
```

## B) Data Model
- **Nothing new is stored.** The examples run publishes the three example policies into the throwaway database of its own environment; it is torn down after the run.
- **The pins** (`.github/examples.env`): the off-catalogue tag, the off-catalogue image and the off-specification commit, as plain shell assignments read by the script and the workflow.
- **The job summary:** one table row per call (14), each with example, kind (supplied, built, clinical trial), expected result, actual result, pass or fail, and for a failing call the list of differing JSON pointers.

## C) Technical Decisions
- **Matching by digest inside the organisation, off-core unchanged** (AC-1 to AC-4): the store already finds a version by organisation and digest; the authority now stops requiring the stored policy id to equal the pinned id. When the state is `authorized`, the OVA hands off-core the request's own reference (`id` and digest as pinned) in addition to the organisation's versions, so off-core's exact match succeeds and the decision is the same as for the document `id`. A digest held only by another organisation is not found by the organisation-scoped lookup, so the answer is the same `not-in-store` as for an unknown digest. Retired-only gives `retired` and `POLICY_UNAVAILABLE` (EC-5).
- **The policy source already reads by digest**: the store-backed policy source resolves by organisation and digest and never compared ids, so the `policy-store` resolution of AC-12 needs no change.
- **Only `ova evaluate` gets digest matching on the command line** (AC-3): the conformance adapter is told the exact authorized references by each case and must keep off-core's exact rule; `build-and-evaluate` and open trust name the policy by its document `id` (spec: Out of Scope), so they keep the exact match.
- **The comparison reports all differences, not only the first** (AC-16): it walks both JSON trees, objects by member name, arrays by position, numbers by value, and collects every pointer where they differ (a missing or extra member, an extra or missing array element, a different value). Supplied requests leave out `/id`, `/evaluator`, `/limitations` and `/request/id`, and add a difference at `/request/id` if it is not the posted request's own `id`. Built requests leave out `/id`, `/evaluator`, `/request` and `/limitations`. `limitations` then follows its own rules: Appendix A supplied must be equal; guides and every built request must have the same number of lines and every line after the first equal; a built request's first line must be PROJ-11's discovery line for its asset. Trace entries are sorted by off-core, so comparing arrays in order does not depend on the order the OFC lists reports (EC-7); the built request's report digests are compared as a set (AC-14).
- **The run is a test class in the E2E module, enabled only with the examples folder** (AC-9 to AC-16): it reuses the E2E module's client, the OpenAPI validation of every answer and the test gateway (keys made at test time, JWKS served on the runner). Without `OVA_EXAMPLES_DIR` it is skipped, so the normal E2E run of `delivery` does not run it. It records a row per call and fails once at the end, so the summary always has all 14 rows.
- **`notYetValid` is counted independently** (AC-14): the run asks the example OFC's report listing for the asset and counts the reports whose `validFrom` is after `evaluatedAt`, and checks the INSPIRE request of 23 March gives 1.
- **The example OFC on its own port** (AC-7): it is started from the off-catalogue checkout's `deploy/compose.examples.yml` with `OFC_EXAMPLES_PORT=18080`; the OVA stays on 8080. The OVA container reaches the OFC as `ofc-examples.test` through Docker's `host-gateway`, which is on `OVA_FETCH_ALLOWED_HOSTS` with the test gateway. Compose starts the loader only after the OFC is ready; the script waits for the loader to exit and fails with its last 50 log lines otherwise (EC-1), before any OVA call.
- **Pins checked first** (AC-6, EC-4): before any image is pulled or built, the script reads the commit from off-catalogue's `vendor/off-specification/SOURCE.md` and fails naming both commits if it differs from the pinned one.
- **Definitions** (AC-8): the script copies the 12 `definitions/*.json` of the three examples from the off-specification checkout into a temporary folder mounted read-only as `OVA_DEFINITIONS_DIR`, and fails if there are not exactly 12.
- **Run locally** (AC-18): the same script runs on a developer's machine with Docker; it needs `git`, `docker compose`, `curl` and a JDK 21.

## D) Dependencies
- No new packages. The workflow uses only actions already pinned in this repository (`actions/checkout`, `actions/setup-java`, `actions/cache`).

## E) Backend Needed?
Yes: the evaluation path of the service and the CLI changes (AC-1 to AC-4); the rest is test and CI code.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none.
- **New secrets (names only):** none. The workflow needs only `contents: read`; the off-catalogue image and both repositories are public.
- **Feature flag:** none.
- **Changed limits:** none. `docs/operations.md` gets a section on the examples run and the amended policy matching.

## G) Cost drivers
- **AC-5 to AC-9 (two environments in one run):** the example OFC with its database, object store, TLS helper, gateway and loader next to the OVA image built from the pull request and PostgreSQL; about 10 to 15 minutes per run, dominated by image build and starts · listed in the spec.
- **AC-1 to AC-4 (matching by digest):** a change to the authority and one extra reference passed to off-core; no new query · listed in the spec.
- **AC-13, AC-14 (builds):** six more calls and the independent `notYetValid` count against the OFC listing · listed in the spec.

## H) Consequences
At the load from the spec (14 calls on 7 reports, 3 profiles, 12 definitions):
- **Memory:** unchanged for the service; the authorized set of an evaluation grows by at most one reference.
- **Response time:** unchanged; the policy state was already one lookup by digest.
- **Storage growth:** none.
- **Running cost:** one GitHub-hosted runner for up to 30 minutes per code change and push to `main`.

## Decision Log
- **Decision:** add the pinned reference to off-core's authorized set when the store authorizes its digest | **Simpler alternative:** pass all of the organisation's versions twice, under their document `id` and under every location `id` | **Why not enough:** location ids are chosen by callers and cannot be listed in advance. (2026-12-11)
- **Decision:** a "by digest" variant of the policy files only for `ova evaluate` | **Simpler alternative:** switch every use of policy files to digest matching | **Why not enough:** the conformance adapter must authorize exactly the references a case names, or it would accept policies the suite expects to be refused. (2026-12-11)
- **Decision:** the run is a JUnit class in `off-evaluator-e2e` driven by a shell script | **Simpler alternative:** a shell script with `curl` and `jq` | **Why not enough:** the comparison needs unit tests (AC-17), the answers are validated against `openapi.yaml` like every E2E call, and tokens are signed with keys made at run time by the existing test gateway. (2026-12-11)
- **Decision:** the pins live in `.github/examples.env`, read by the script and the workflow | **Simpler alternative:** literals in the workflow | **Why not enough:** the local run (AC-18) must use the same pins without copying them. (2026-12-11)
- **Decision:** the E2E module now runs its unit tests in every build and excludes the E2E classes unless the profile `e2e` is active | **Simpler alternative:** put the comparison and its tests into the server module | **Why not enough:** the comparison is test code of the run and would otherwise end up in a module whose JAR is shipped. (2026-12-11)

## Implementation
- **Core:** `StorePolicyAuthority` finds the pinned policy by organisation and digest only; `EvaluationService` adds the pinned reference to off-core's authorized set when its state is `authorized`. `PolicyFiles.byDigest` is used by `ova evaluate`; the conformance adapter, `build-and-evaluate` and open trust keep the exact match. `openapi.yaml` describes `record.trustPolicy.state` accordingly.
- **Run:** `.github/scripts/run-examples` (pins from `.github/examples.env`), `deploy/compose.examples.yml`, `.github/workflows/examples.yml`; the E2E module's `SpecificationExamplesE2eTest` and `DecisionComparison`. The E2E module now runs its unit tests in every build and excludes `*E2eTest` classes unless the profile `e2e` is active. `.factory/setup.json` gets the check `compose-examples`.
- **Deviations from the design:** none in behaviour. The clinical-trial check counts the error naming each declared extension by its pointer `/requiredExtensions/<n>` or its URI, since off-core's message names both.
