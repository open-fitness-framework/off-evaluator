# QA Report: PROJ-16 Verify complete discovery and replay (#79)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-27 · **Commit:** `88d974d` (plus this report)

## Result
**Production-ready:** Yes
- Acceptance criteria: 4 of 4 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: six listed items on three pages give exactly the four expected `id` and `digest` pairs, once each and in digest order; the not yet valid report is left out. All six rotations of the listing give the same request bytes (`RequestBuilderTest.proj16Ac1…`).
- ✅ AC-2: over `POST /v1/evaluations:build`, `FIT` without the negative report on page 2 and `NOT_ASSESSABLE` with it. It is pinned; `height-completeness` is `CONFLICT` with `CONFLICTING_EVIDENCE`, and its accepted trace names the report with `FAIL` (`BuildApiTest.proj16Ac2…`).
- ✅ AC-3: the returned request, serialized with JCS and posted to `POST /v1/evaluations`, gives the same whole decision except `id`, `decidedAt` and the first line of `limitations`, which is the submitted-only line. The JCS bytes match the digest in `decision.request` (`BuildApiTest.proj16Ac3AndAc4…`).
- ✅ AC-4: both sensitivity checks fail as required, see below.

## Sensitivity checks (AC-4)
Both are permanent tests that expect the comparison to fail. For this report the expectation was also removed temporarily, to see the plain failure; the changes were reverted.

| Change | Result |
|---|---|
| One eligible report omitted from the last page, all three pages still read | The exact-pin comparison fails: "could not find the following elements", listing only the omitted `id` and `digest` pair |
| One accepted trace entry in the replayed decision changed from `FAIL` to `PASS`, `result` still `NOT_ASSESSABLE` | The replay comparison fails; the two documents differ only in that entry |
| Extra: the builder temporarily changed to pin only the first page's reports while reading and counting every page | The AC-1, AC-2 and AC-3 tests all fail |

## Edge Cases
- ✅ EC-1: empty listing gives an empty `reportResources` (existing `BuildApiTest.ec1…`); an unreadable second page gives `503 OFC_UNAVAILABLE` with `Retry-After` and no decision (`BuildApiTest.proj16Ec1…`).
- ✅ EC-2: the report valid from `evaluatedAt` itself and the withdrawn report are both pinned (in the AC-1 fixture).
- EC-3: outside the replay scenario by definition; nothing to test.

## Measured Limits
- No criterion states a limit.

## Bugs
- None.

## Security
- No findings. Only tests changed. Keys and signed reports are made when the tests run; none is committed.

## Automated Tests
- `./mvnw -B spotless:check` and `./mvnw -B verify`: green (core 304, server 292, conformance adapter 32, E2E module 11 tests that need no running service; coverage gates met).
- New: 2 tests in `RequestBuilderTest`, 3 in `BuildApiTest`.
- The E2E tests against the image are unchanged and were not run here (no Docker in the factory container).

## Screenshots
- None: the feature has no UI.
