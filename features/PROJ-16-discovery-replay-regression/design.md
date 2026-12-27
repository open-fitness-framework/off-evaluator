# Design: PROJ-16 Verify complete discovery and replay

**Spec:** [spec.md](spec.md)

## A) Components
```
Tests only, no change to the product
+-- Core: request builder tests
|   +-- exact pins over several pages, in any listing order (AC-1, EC-2)
|   +-- proof that a missing later-page pin is noticed (AC-4)
+-- Server: build tests over HTTP
    +-- FIT without, NOT_ASSESSABLE with the later-page negative report (AC-2)
    +-- replay of the returned request, whole decision compared (AC-3)
    +-- proof that a changed trace entry is noticed (AC-4)
    +-- unreadable later page over HTTP (EC-1)
```

## B) Data Model
Nothing is stored. The fixtures are a few reports, signed with keys made when the test runs and listed by the existing in-process stand-in for the Catalogue.

## C) Technical Decisions
- **Exact pins are tested in the core:** the core test sees the exact request bytes the builder makes, which AC-1 compares.
- **Expected pins come from the fixture, not from the builder:** the test derives each address and digest from the reports it listed, so an omission cannot hide in both sides of the comparison (AC-1).
- **Decision and replay are tested through the two public HTTP endpoints,** with a real policy store and sign-in (AC-2, AC-3).
- **The two decisions are compared as whole JSON documents** after removing `id`, `decidedAt` and the first line of `limitations` (AC-3). A member added later is compared without changing the test.
- **The sensitivity checks stay in the test suite:** each one feeds the shared comparison a deliberately damaged input and expects it to fail (AC-4). QA additionally breaks the builder temporarily and records the result.

## D) Dependencies
- No new packages.

## E) Backend Needed?
No. The existing endpoints are tested as they are.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none
- **Changed limits:** none

## G) Cost drivers
- **AC-2 and AC-3:** the signed multi-page scenario and its replay over HTTP need the server test set-up with a database · listed in the spec

## H) Consequences
At the load from the spec (a few signed reports over several pages):
- **Memory:** unchanged
- **Response time:** unchanged; the build runs a few more short tests
- **Storage growth:** unchanged
- **Running cost:** none

## Decision Log
- **Decision:** extend the two existing test classes and their set-up | **Simpler alternative:** strengthen the existing single-page replay test in place | **Why not enough:** it lists one report on one page, so it never covers later-page evidence (AC-2, AC-3). A new class would only copy the server set-up. (2026-12-27)
- **Decision:** a small whole-document comparison in the server test | **Simpler alternative:** reuse the comparison of the end-to-end module | **Why not enough:** it belongs to another module's tests and deliberately ignores the evaluator and the request reference, which AC-3 includes. (2026-12-27)
- **Decision:** keep the scenario in the in-process HTTP tests | **Simpler alternative:** none; the alternative is adding it to the end-to-end tests against the image | **Why not enough:** the same code is covered in every build without Docker, so a second copy would add cost and no criterion asks for it. (2026-12-27)

## Implementation
- **Core (`RequestBuilderTest`):** six listed items on three pages (one not yet valid, one digest listed twice on different pages, one valid from `evaluatedAt` itself, one withdrawn, one negative), compared with the exact expected pins in every rotated listing order; plus the check that a missing later-page pin is noticed.
- **Server (`BuildApiTest`):** the pair of builds with and without the later-page negative report, the replay with the whole decision compared, the check that a changed trace entry is noticed, and an unreadable second page.
- **Deviations from the plan:** none. No product code changed.
