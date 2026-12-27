# Design: PROJ-17 Evaluate once and reuse the report inventory

**Spec:** [spec.md](spec.md)

## A) Components
```
Core
+-- Evaluation service: one evaluation call returns the decision and the report inventory
|   +-- the second preparation pass is removed (AC-1)
|   +-- record: reports from that inventory, definitions from the pinned profile (AC-2)
Tests
+-- preparation counter: resolve, verify and parse work per report (AC-1)
+-- equivalence: decision and record against the former two-pass calculation (AC-2, AC-3)
QA (not part of the product)
+-- both revisions on the same input bytes, output compared (AC-2, AC-3)
+-- both revisions at 1,000 reports: CPU time and peak memory (AC-5)
```

## B) Data Model
Nothing is stored and no format changes.

## C) Technical Decisions
- **Use off-core's combined call:** until now the service asked off-core for the decision and then prepared all reports again to get the inventory. off-core 0.3.0 returns both from one run, also with the discovery statement of a built evaluation (AC-1, AC-2, EC-3).
- **Read the profile from the resolved bytes:** the combined result does not hold the profile, which the record needs for its list of definitions. The service already reads it this way when an evaluation ends early; completed evaluations now do the same. It is one small document and no report work (AC-2).
- **Early endings stay as they are:** an invalid request and a resolution limit never reached the second pass; an error decision has no inventory, so its reports stay `not-checked` (AC-3).
- **Count the work from outside the product:** the test registers a counting cryptography provider for its own duration. off-core hashes a report when it resolves it, checks its signature when it verifies it, and hashes the parsed payload after parsing it, so each step is counted per report without a test hook in the product (AC-1).

## D) Dependencies
- No new packages.

## E) Backend Needed?
Yes, one change inside the existing evaluation service. No API change.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none
- **Feature flag:** none; the output is the same, and a flag would keep the second pass alive
- **Changed limits:** none

## G) Cost drivers
- **AC-2 and AC-3:** equivalence needs both revisions run on the same signed reports · listed in the spec
- **AC-5:** paired measurements of the real process · listed in the spec

## H) Consequences
At the load from the spec (1,000 supplied reports of about 2 KiB):
- **Memory:** no higher; reports are parsed once instead of twice (limit: 1 GB container)
- **Response time:** lower by about one preparation pass (limit: 10 s)
- **Storage growth:** unchanged
- **Running cost:** none

## Decision Log
- **Decision:** a distinct report is a distinct pinned reference (`id` and digest), as off-core counts it | **Simpler alternative:** count by bytes only | **Why not enough:** the same bytes under two ids are two references to off-core, and changing off-core is out of scope (2026-12-27)
- **Decision:** counting cryptography provider in the test | **Simpler alternative:** a package-private hook around the resolver | **Why not enough:** it adds product code for a test and would count lookups only, not verification and parsing (2026-12-27)
- **Decision:** read the profile again from its bytes | **Simpler alternative:** none simpler; keeping the preparation call for the profile alone | **Why not enough:** it would prepare every report a second time (2026-12-27)

## Implementation
- As planned. `EvaluationService` makes one off-core call; its public methods and the record are unchanged.
- Tests: `PreparationCounter` (the counting provider) and `SinglePassEvaluationTest`, plus one built evaluation in `RequestBuilderTest`. The counting tests fail on the previous code.
- No deviations.
