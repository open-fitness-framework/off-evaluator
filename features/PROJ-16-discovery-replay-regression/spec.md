# PROJ-16: Verify complete discovery and replay

**Status:** Planned
**Created:** 2026-12-27

## Dependencies

- [PROJ-7](../PROJ-7-evaluation/spec.md) defines supplied evaluation and decision output.
- [PROJ-11](../PROJ-11-request-building/spec.md) AC-13 to AC-15 define pagination and pins, AC-25 defines replay equality, and AC-26 defines stability across listing order.

## User Stories

- As a data consumer using discovery, I want all eligible reports from the Catalogue pages in the pinned request so that relevant negative evidence is considered even when it appears late in the listing.
- As a caller retaining a decision, I want to replay its pinned request and recover the same decision and traces when the pinned inputs and evaluation configuration are available.

## Out of Scope

- Changes to discovery scope, wording, or consistency guarantees tracked in [off-specification #37](https://github.com/open-fitness-framework/off-specification/issues/37).
- Changes to availability or replay after deletion tracked in [off-specification #38](https://github.com/open-fitness-framework/off-specification/issues/38), and portable report inventories tracked in [off-specification #25](https://github.com/open-fitness-framework/off-specification/issues/25).
- Request assembly refactoring and single-pass evaluation (PROJ-17).

## Acceptance Criteria

- [ ] AC-1: Given a stable Catalogue fixture spanning at least two report pages with eligible reports on each page, a report whose `validFrom` is later than `evaluatedAt`, and a repeated listing for the same report digest, when the OVA builds a request, then the test compares the whole ordered `reportResources` array against the expected `id` and `digest` pairs derived from the fixture. Every distinct eligible digest is represented once, in digest order, with the artifact URL required by PROJ-11 AC-15. Given the same reports in a different listing order, the resulting JCS request bytes are the same.
- [ ] AC-2: Given a signed, matching negative report listed after the first page and a fixture whose expected result is `NOT_ASSESSABLE` with that report and `FIT` when only that report is absent, when the OVA builds each request through `POST /v1/evaluations:build`, then both results match those independently expected values. With the report, the negative report is pinned, the affected requirement has the outcome `CONFLICT` with the reason `CONFLICTING_EVIDENCE`, and its `acceptedTrace` contains the negative report's payload ID with the predicate result `FAIL`.
- [ ] AC-3: Given the complete multi-page build from AC-2, when the same organisation posts the returned request serialized with JCS to `POST /v1/evaluations` with the same Catalogue content, policy store, evaluator identity and supported definitions, then the entire `decision` JSON matches after excluding only `id`, `decidedAt` and the first line of `limitations` as in PROJ-11 AC-25. The replay has the submitted-only first line. The equality includes the pinned request reference, requirement results, traces, errors and all other limitations.
- [ ] AC-4: Given the test harness omits the eligible later-page pin while leaving the page traversal intact, when the exact-pin regression runs, then the assertion fails on the missing pair. Given a change only to a trace entry in the replayed decision, when the replay comparison runs, then it fails even though the top-level result is equal. Record both checks in the factory QA report.

## Edge Cases

- EC-1: An empty listing still yields an empty `reportResources` array under PROJ-11. A later page that cannot be read still yields `503 OFC_UNAVAILABLE` with `Retry-After` and no decision, as in PROJ-11 AC-18.
- EC-2: A report with `validFrom` equal to `evaluatedAt` is eligible. A report withdrawn from Catalogue remains eligible under `withdrawn=include` and the existing time rule.
- EC-3: A changed policy, unavailable pinned artifact or changed definition configuration falls outside the replay equivalence scenario in AC-3.

## Load and limits

- **Expected load:** The normal workload remains that of PROJ-11. The regression fixture uses a few signed reports split across pages, including a page after the first that matters to the outcome.
- **Limits:** PROJ-11 discovery and response time limits apply. This feature adds no performance limit.

## Technical Constraints

- None.

## Open Questions

- None.

## Product Decisions

- **Verify the existing discovery and replay contract** (2026-12-27). Exact pairs and expected results catch omissions even when the request stays stable across listing orders. Full decision equality catches trace changes even when the result stays the same.
  - Rejected: comparing counts and scalar outcomes alone, because those checks can pass with the wrong pins or changed traces.
- **Test the multi-page build and replay through HTTP** (2026-12-27). The test covers the public transition from discovered evidence to an independently supplied request.
  - Rejected: testing the pagination outcome separately from a single-page HTTP replay, because that omits direct replay coverage of later-page evidence.
- **The later-page negative report turns `FIT` into `NOT_ASSESSABLE`** (2026-12-27, #79). `FIT` needs passing evidence for every requirement, so a trusted negative report added to it gives `CONFLICT` (OFF 0.3 Section 10.4), never `NOT_FIT`. The pair shows that a missed later page would wrongly give `FIT`.
  - Rejected: `NOT_ASSESSABLE` without and `NOT_FIT` with the report as the only evidence for its requirement, because a missed page would then not show as a false `FIT`.
  - Rejected: `FIT` and `NOT_FIT` from fixtures that differ in more than the negative report, because the test would not isolate its effect.

## Accepted cost drivers

- AC-2 and AC-3, the signed multi-page HTTP scenario and its replay (notable). Kept to cover the later-page report from discovery through both public HTTP endpoints (2026-12-27).
