# PROJ-14: Specification examples end to end

**Status:** Planned
**Type:** Product
**Created:** 2026-12-11

## Dependencies
- PROJ-7 (evaluation of supplied requests) and PROJ-9 (`ova evaluate`): this feature changes how a pinned trust policy is matched (AC-1 to AC-4), amending PROJ-7 AC-18 and AC-33 and PROJ-9's `--policy`
- PROJ-11 (request building): `POST /v1/evaluations:build`, discovery, the discovery line, `record.discovery`
- PROJ-4 and PROJ-5 (policy store and API): publishing policies with their exact bytes, versions by digest within an organisation, the roles
- PROJ-6 (resolvers): artifacts from the OFC by digest, the policy store
- PROJ-2 (CI): gateway keys generated at test time, the image build
- open-fitness-framework/off-catalogue release `v0.1.1`: the example environment `deploy/compose.examples.yml` and the image `ghcr.io/open-fitness-framework/off-catalogue:0.1.1`, holding the examples of off-specification commit `6caf96d` (already released)
- open-fitness-framework/off-specification commit `6caf96d88144d33ad4200ed0685f06462a8c3778`: the example requests, trust policies, definitions and expected decisions, the clinical-trial requests

## User Stories
- As a maintainer of the OVA I want every documented decision of the specification reproduced by the running service, from supplied requests and through the request builder, so that I know the OVA decides what the specification says.
- As a maintainer I want the run to fail with the exact members that differ, so that a regression or a specification change is found in minutes.
- As a caller who pins a trust policy by its location, as the specification's examples do, I want the OVA to recognise my organisation's policy by its digest, so that a documented request evaluates as documented.
- As a reviewer of the PRD's success criteria I want one CI run that shows the six documented requests and the clinical-trial guide, so that the criteria are checked and not only claimed.

## Out of Scope
- Reproducing the clinical-trial decisions themselves (E1, E2, E4 are not supported; status lists and evidence are not part of the examples); building those requests.
- Open trust on the examples (PROJ-12 tests it).
- The conformance suite (PROJ-9's `conformance` workflow).
- Making the run a required check; the maintainers decide after the first runs.
- Running the examples in the factory's job (no Docker daemon there): the run is proven in CI on the pull request.
- Copying example files into this repository.
- Newer example commits or OFC releases: a later change of the pins.
- The wording of the guides' first `limitations` line ("…by the evaluator."): free text, not normative.
- Matching a built request's policy by digest: builds keep naming a policy by its document `id` (PROJ-11 AC-7, AC-8).

## Acceptance Criteria

### A pinned trust policy is matched by digest (amends PROJ-7 AC-18, AC-33 and PROJ-9)
- [ ] AC-1: Given an evaluation in the service (supplied or built), then the pinned trust policy is authorized when the caller's organisation holds a version with the pinned digest that is not retired, whatever the pinned `id`; off-core receives the request's own reference (`id` and digest as pinned) among the authorized policies, so the decision equals the one for the policy's document `id`.
- [ ] AC-2: Given such an evaluation, then `record.trustPolicy` has the `id` and digest as pinned and `state` `authorized` (a version with that digest that is not retired), `retired` (only retired versions with that digest) or `not-in-store` (no version of the caller's organisation has that digest).
- [ ] AC-3: Given `ova evaluate --policy <file>`, then a pinned trust policy whose digest equals the SHA-256 of one of the policy files is authorized, whatever the pinned `id`; the files are authorized under their document `id` as before.
- [ ] AC-4: Given a digest that only another organisation holds, then the decision is `POLICY_UNAVAILABLE` with `state` `not-in-store`, exactly as for a digest nobody holds; nothing about the other organisation is revealed.

### The run and its pins
- [ ] AC-5: Given the workflow `examples`, then it runs on pull requests that change anything outside `docs/**`, `features/**` and `**/*.md`, on pushes to `main` and on demand; it is not a required check, ends within 30 minutes, builds and tests only (nothing is published), and passes `actionlint`.
- [ ] AC-6: Given the run, then the off-catalogue tag `v0.1.1`, the image `ghcr.io/open-fitness-framework/off-catalogue:0.1.1` and the off-specification commit `6caf96d88144d33ad4200ed0685f06462a8c3778` are set in one place in the repository; before anything else the run checks that off-catalogue's `vendor/off-specification/SOURCE.md` names that commit, and otherwise fails naming both commits.
- [ ] AC-7: Given the run, then the example environment is started from the off-catalogue checkout with that image on a port other than the OVA's, and the run waits until its `loader` has exited `0`; a loader that fails ends the run before any OVA call, with the loader's last log lines.
- [ ] AC-8: Given the run, then the OVA runs from an image built from the pull request's code, with PostgreSQL and `ova migrate`, with `OVA_OFC_BASE_URL` at the example OFC (its host on `OVA_FETCH_ALLOWED_HOSTS`) and `OVA_DEFINITIONS_DIR` holding the 12 definition documents of the three examples from the off-specification checkout; gateway keys are generated at run time, and no key, token or JWS is committed.
- [ ] AC-9: Given one organisation, when the three examples' `trust-policy.json` files are published through `POST /v1/policies` with a token holding `ova:policy-admin`, then each is stored with its exact bytes and its digest equals the digest the example requests pin.

### Supplied requests
- [ ] AC-10: Given each of the six documented requests (`appendix-a/request.json`, the two `inspire-road-network/requests/*.json`, the three `tree-vitality-orthoimagery/requests/*.json`), when its exact bytes are posted to `POST /v1/evaluations` as `application/json` with a token holding `ova:evaluate` and `decidedAt` set to the expected decision's `decidedAt`, then the answer is `200` and the decision equals the expected decision in every member except `id`, `evaluator`, `limitations` and `request.id`; `request.digest` equals the expected decision's, and `request.id` is the posted request's own `id` (PROJ-7 AC-27).
- [ ] AC-11: Given such a decision, then for Appendix A `limitations` equals the expected decision's; for each guide it has the same number of lines and every line after the first equal.
- [ ] AC-12: Given such a decision, then in the record every pinned artifact is `resolved`, the reports from the source `ofc` and the policy from `policy-store`, `record.trustPolicy.state` is `authorized`, and no report is `not-checked`.

### Built requests
- [ ] AC-13: Given each of the six documented requests, when `POST /v1/evaluations:build` is called with its `subject`, `scope`, `purpose` and `evaluatedAt`, `trustPolicy` with the example policy's document `id` and the digest the request pins, and `decidedAt` set to the expected decision's `decidedAt`, then the answer is `200` and the decision equals the expected decision in every member except `id`, `evaluator`, `request` and `limitations`; the first line of `limitations` is PROJ-11's discovery line, and the other lines follow AC-11.
- [ ] AC-14: Given such a build, then the built request pins the same profile digest, the same policy digest and exactly the same set of report digests as the documented request; `record.discovery` has the profile found by `purpose`, `pinned` equal to the documented number of reports, and `notYetValid` equal to the number of the asset's reports in the example environment whose `validFrom` is after `evaluatedAt` (1 for the INSPIRE request of 23 March).

### Clinical trial
- [ ] AC-15: Given the two requests of `clinical-trial-submission/requests/` from the off-specification checkout, when their exact bytes are posted to `POST /v1/evaluations`, then each decision is an evaluation error with `result` `null` and exactly three errors, all with code `UNSUPPORTED_EXTENSION`, one per declared extension (E1, E2, E4); `record.reports` is empty and nothing is resolved.

### Output and documentation
- [ ] AC-16: Given a run, then the job summary has one table row per call (14: six supplied, six built, two clinical trial) with the example, the kind of call, the expected and the actual result and pass or fail; for every call that differs it lists the JSON pointers of all differing members; the run fails if any call differs.
- [ ] AC-17: Given the comparison, then unit tests show that it reports a decision that differs from the expected one in a single trace entry, an extra `limitations` line or an `errors` code, each with its JSON pointer, and accepts the differences AC-10, AC-11 and AC-13 allow.
- [ ] AC-18: Given `docs/operations.md`, then it has a short section on the examples run: what it checks (the PRD's success criteria on documented decisions), where the pins are, and how to run it locally with Docker.

## Edge Cases
- EC-1: The example OFC does not become ready, or its loader fails → the run fails before any OVA call and says so (AC-7).
- EC-2: A trust policy is published twice (a re-run against the same database) → `200` unchanged, the same digest; the run goes on.
- EC-3: A guide's first `limitations` line reads "…no discovery was performed by the evaluator." → tolerated (AC-11); in Appendix A any difference fails.
- EC-4: The pins name a commit that off-catalogue's vendored copy does not → the run fails at the start (AC-6), never compares against the wrong expected decisions.
- EC-5: A request pins its policy by a location id and the organisation holds those bytes only retired → `POLICY_UNAVAILABLE`, `state` `retired` (AC-2).
- EC-6: Two organisations hold the same policy bytes → each authorizes its own; a request of either organisation evaluates.
- EC-7: The OFC lists the example reports in another order → the built request is the same (PROJ-11 AC-26); the comparison does not depend on order.

## Load and limits
- **Expected load:** 14 calls on 7 reports, 3 profiles and 12 definitions, all small; the run's time is dominated by starting the two environments.
- **Limits:** the run ends within 30 minutes (AC-5). No other limit: the examples are far below every budget of PROJ-7 and PROJ-11.

## Technical Constraints
- None.

## Open Questions
- [ ] _none_

## Product Decisions
- **The examples are reproduced through the API** (2026-12-11): supplied requests through `POST /v1/evaluations` with the policies published to the store, built requests through `POST /v1/evaluations:build`, against the example OFC, so that the store, the resolvers, discovery and the statement are all exercised.
  - Rejected: the CLI only (`ova build-and-evaluate`, and `ova evaluate` with JWS bytes fetched first), because it would not show that the service reproduces the documented decisions.
- **Inputs come from two pinned checkouts in CI, nothing is copied** (2026-12-11): off-catalogue `v0.1.1` for the environment, off-specification `6caf96d` for every example file including the clinical trial; the run checks that the OFC's vendored copy names the same commit; the specification's `TEST-ONLY` private keys never enter this repository.
  - Rejected: copying the example files into the test resources, because it adds about 40 files, a sync script and checksums, and the copy would have to leave out the keys.
- **A pinned trust policy is matched by its digest within the organisation** (2026-12-11): the examples pin policies by a location id (e.g. `https://city.example/policies/off/3.json`), while a policy's document `id` is another (`https://city.example/policies/off`); off-core authorizes by exact reference, and the OVA had authorized only the document `id`, so every documented request would have ended in `POLICY_UNAVAILABLE`. An `ArtifactRef`'s `id` is a retrieval name (§4.3, reports are pinned by location too), and within an organisation the digest alone identifies a version (PROJ-5). This amends PROJ-7 AC-18 and AC-33 and PROJ-9's `--policy`; builds keep naming a policy by its document `id`.
  - Rejected: a separate revision of PROJ-7 and PROJ-9 first, because it is the same change with two specs and two handovers.
- **`request.id` is left out of the supplied comparison, `request.digest` is not** (2026-12-11, factory question on #60): the expected decisions pin each request by its file location (`….json`, as in `artifacts.json`), while the request's own `id` has no suffix, and PROJ-7 AC-27 writes the request's own `id`; the digests are equal, and they are what pins the bytes.
  - Rejected: a request-location parameter on `POST /v1/evaluations` written into `decision.request.id`, because it adds API surface only for this test and amends PROJ-7 AC-27.
  - Rejected: leaving the whole `request` member out, because the digest check would be lost.
- **"Reproduces" means every member but `id`, `evaluator` and, for the guides, the first `limitations` line** (2026-12-11): as off-core's own example tests, but stricter where the OVA can be: `decidedAt` is set from the expected decision, Appendix A's `limitations` must be equal, the guides' other lines must be equal. Built requests also differ in `request` and in the discovery line, and must pin exactly the documented digests.
- **A separate, non-required workflow like `conformance`** (2026-12-11): it runs on code changes, on `main` and on demand, reports per call with the differing pointers, and the maintainers decide on making it required after the first runs.

## Accepted cost drivers
- AC-5 to AC-9 "the run with two environments" (notable): the example environment from the off-catalogue checkout next to the OVA built from the pull request, PostgreSQL, gateway keys generated at run time and waiting for the loader; kept, because only the running service shows that the documented decisions are reproduced (2026-12-11).
- AC-1 to AC-4 "a pinned trust policy matched by digest" (notable): changes PROJ-7's evaluation path and record and PROJ-9's CLI; kept, because without it no documented supplied request can be reproduced as documented (2026-12-11).
- AC-13 and AC-14 "the examples through the builder" (notable): six more calls and checks of the built request and `record.discovery`; kept, because it is a PRD success criterion and the only proof that discovery against a real OFC finds exactly the documented reports (2026-12-11).
