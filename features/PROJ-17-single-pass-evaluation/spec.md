# PROJ-17: Evaluate once and reuse the report inventory

**Status:** Planned
**Created:** 2026-12-27

## Dependencies

- [PROJ-7](../PROJ-7-evaluation/spec.md) defines the decision, report inventory, record and resource limits.
- [PROJ-16](../PROJ-16-discovery-replay-regression/spec.md) provides the discovery and replay regression.
- The Evaluator already consumes `off-core` 0.3.0. Its [combined decision and inventory API](https://github.com/open-fitness-framework/off-core/blob/v0.3.0/off-core/src/main/java/org/openfitnessframework/off/core/eval/Evaluator.java) supports the caller's evidence-set statement as well as supplied evidence.

## User Stories

- As an operator, I want a completed evaluation to prepare each distinct report once so that returning the inventory uses less CPU when an evaluation has many reports.
- As an evaluation caller, I want the same decision, pinned request and evaluation record so that existing audit and replay workflows remain valid.

## Out of Scope

- Response schema, discovery, report inventory format, trust policy authorization, resolver ordering, cache semantics and lookup limit changes.
- A concurrency or resource-budget increase and a new latency target.
- Changes in `off-core`, new dependencies and new production metrics.

## Acceptance Criteria

- [ ] AC-1: Given a completed evaluation with reports resolved to the pinned bytes, when the OVA returns a decision and its report inventory, then report resolution within the evaluation, verification and parsing use a single preparation pass for each distinct report. The inventory comes from that same pass. Provide evidence from a focused test or a recorded instrumented run of the normal evaluation path with a fixture containing distinct and duplicate report references. Count preparation work on resolved bytes independently of upstream fetches.
- [ ] AC-2: Given the same pinned request, verified artifact bytes, policy authorization, supported definitions, evaluator identity, decision ID and fixed timestamps (including the start of discovery for a build) on both revisions, when supplied and built evaluations complete, then the decision JCS bytes and pinned request bytes match their respective baselines. The record retains the same ordered report references, statuses, exclusion reasons and duplicate targets, and the same definition identities and support markers, trust policy state and resolution record. The cases cover accepted, excluded, duplicate and irrelevant reports, including exclusion before matching and exclusion recorded only in a requirement trace.
- [ ] AC-3: Given an invalid request, a valid request whose policy is retired or outside the caller's organisation, and a resolution resource-limit or deadline case, when each request takes its existing early-ending path, then the decision, request and record match the respective baseline with fixed decision identity and time. The record has an empty report inventory for an invalid request and one `not-checked` entry per pin for the valid requests. Definition and resolution information follows the corresponding baseline path.
- [ ] AC-4: Given the updated Evaluator, when the existing supplied evaluation, discovery and replay, and capacity suites run, then they pass, including PROJ-16 replay, PROJ-7 AC-42 and AC-46, and PROJ-11 AC-37.
- [ ] AC-5: Given the PROJ-7 AC-46 workload of 1,000 supplied reports of about 2 KiB, when the baseline revision and candidate are benchmarked under the same JDK, heap settings, container limits, fixture, and warm-up procedure, then the QA report records the baseline and candidate revisions, command, configuration, the Evaluator process CPU time and peak resident memory (RSS) for each of at least five measured runs per revision, and the median of each measure for each revision. Use the same measurement method for both revisions and explain any measured regression or inconclusive result. The single-pass check in AC-1 is the deterministic efficiency check.

## Edge Cases

- EC-1: Duplicate report references still have one inventory entry per request position. They point to the same primary entry as before, even though their distinct report bytes need preparation once.
- EC-2: A report excluded during preparation and a report excluded only by a requirement trace keep their respective existing reason codes. A report with no accepted or excluded trace after preparation keeps its existing `irrelevant` status.
- EC-3: A built evaluation retains its discovery limitation and any other existing limitations. Early errors retain the existing `not-checked` behavior.

## Load and limits

- **Expected load:** Use the existing 1,000-report benchmark workload and the existing PROJ-7 capacity scenarios. PROJ-7 and PROJ-11 still govern the maximum supported inputs and concurrency.
- **Limits:** Existing 10-second supplied evaluation and 15-second discovery checks at their specified loads and the existing 1 GB container capacity check apply (AC-4). The before-and-after comparison in AC-5 adds no percentage speedup or memory budget.

## Technical Constraints

- None.

## Open Questions

- None.

## Product Decisions

- **Keep decisions and records equivalent while removing the second preparation pass** (2026-12-27). This is a performance change on the Evaluator boundary. The Core release already supports the required outcome.
  - Rejected: reducing the information in the record, because it would change audit behavior.
- **Measure the improvement and retain the existing release gates** (2026-12-27). Direct CPU and memory measurements give operators context while a deterministic preparation check avoids a timing-dependent new gate.
  - Rejected: relying only on wall-clock acceptance tests, because they cannot isolate whether the second preparation pass was removed.

## Accepted cost drivers

- AC-2 and AC-3, decision and inventory equivalence across completed and early-ended cases (notable). Kept to cover both traces and audit fields during the refactor (2026-12-27).
- AC-5, paired CPU and peak memory measurements on the existing workload (notable). Kept to quantify the effect without adding a timing-sensitive release threshold (2026-12-27).
