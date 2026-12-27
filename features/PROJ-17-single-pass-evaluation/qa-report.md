# QA Report: PROJ-17 Evaluate once and reuse the report inventory (#83)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-27 · **Commit:** `0885900` (plus this report) · **Baseline:** `7da2e05` (`main` when the build started)

## Result
**Production-ready:** Yes
- Acceptance criteria: 5 of 5 passed (AC-4: the checks in the 1 GB container run in CI, there is no Docker in the factory container)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: each distinct report is resolved, verified and parsed once inside the evaluation, for supplied and built evaluations. The fixture has eight references: distinct reports, the same reference twice, one payload signed twice, and one missing report (`SinglePassEvaluationTest.ac1…`, `RequestBuilderTest.proj17…`). Run against the previous service code, the same tests fail and count two passes.
- ✅ AC-2, AC-3: see "Comparison with the baseline". Permanent tests also check every report status, reason and duplicate target, and compare decision and report entries with the former two calls (`SinglePassEvaluationTest.ac2…`, `ac3…`).
- ✅ AC-4: all existing suites pass, including the PROJ-16 replay. PROJ-7 AC-42, PROJ-7 AC-46 and PROJ-11 AC-37 pass against the runnable JAR, see "Measured Limits".
- ✅ AC-5: see "CPU time and peak memory". CPU time per evaluation is 41 % lower; the memory comparison is inconclusive.

## Comparison with the baseline (AC-2, AC-3)
The compiled classes of both revisions ran in one program, each in its own class loader, on the same signed reports, policy and stand-in Catalogue, with a fixed clock and decision ID. For each case the decision (JCS bytes), the request bytes and the whole record (with the discovery record for builds) were written to files. All 45 files of the 15 cases are byte-identical.

| Path | Cases |
|---|---|
| Completed, supplied | mixed reports, `FIT`, `NOT_FIT`, no reports |
| Completed, built | mixed reports over three listing pages |
| Ended early, supplied | not JSON, required extension, other purpose, profile missing, policy retired, policy outside the organisation, total byte limit, deadline |
| Ended early, built | policy retired, total byte limit |

The mixed cases cover accepted, duplicate and irrelevant reports, and these exclusions: `UNTRUSTED_ISSUER`, `INVALID_SIGNATURE`, `SUBJECT_MISMATCH`, `EXPIRED`, `REPORT_ID_EQUIVOCATION`, `REPORT_UNAVAILABLE` (supplied only), and `INVALID_VALUE` and `PARAMETERS_MISMATCH`, which only a requirement trace records.

## Edge Cases
- ✅ EC-1: one entry per request position; both kinds of duplicate point to the same primary as before.
- ✅ EC-2: reason codes from preparation and from the trace are unchanged; a report without a trace entry stays `irrelevant`.
- ✅ EC-3: a built evaluation keeps its discovery limitation; early endings keep `not-checked`.

## Measured Limits
Runnable JAR with a 600 MB heap (what the image gets in its 1 GB container), PostgreSQL 19, one run of the E2E suites:
- ✅ PROJ-7 AC-46: the whole test with 1,000 supplied reports, signing included, took 2.6 s (limit for the answer: 10 s).
- ✅ PROJ-11 AC-37: the whole test with 1,000 listed reports, signing included, took 4.5 s (limit for the answer: 15 s).
- ✅ PROJ-7 AC-42: passed; no `OutOfMemoryError`, the process kept running.

### CPU time and peak memory (AC-5)
| Run | Baseline CPU (ms) | Candidate CPU (ms) | Baseline peak RSS (MiB) | Candidate peak RSS (MiB) |
|---|---|---|---|---|
| 1 | 2,237 | 1,333 | 206 | 211 |
| 2 | 2,180 | 1,250 | 213 | 218 |
| 3 | 2,083 | 1,400 | 211 | 215 |
| 4 | 2,093 | 1,247 | 203 | 205 |
| 5 | 2,410 | 1,290 | 202 | 219 |
| **Median** | **2,180** | **1,290** | **206** | **215** |

- **Revisions:** baseline `7da2e05`, candidate `0885900`, each as its runnable JAR.
- **Command:** `taskset -c 1 java -Xmx600m -XX:+ExitOnOutOfMemoryError -jar <revision>.jar serve --port 18080`
- **Configuration:** OpenJDK 21.0.13.1, one CPU core, 600 MB heap, serial garbage collector (the JDK's choice on one core), the definitions of `deploy/test-definitions/`, a local PostgreSQL 19. No container limit was set, for either revision. The client ran on other cores.
- **Workload:** the same 1,000 reports for all runs, made like those of the PROJ-7 AC-46 test and sent as multipart. They average 3,956 bytes, not the "about 2 KiB" of the criterion, as in the existing test.
- **Procedure:** a new process per run, the order of the revisions swapped every run; 8 evaluations to warm up, then 3 measured one after another. Every answer was `FIT`.
- **CPU:** user plus system time of the process from `/proc/<pid>/stat`, per evaluation (mean of the 3).
- **Memory:** `VmHWM` from `/proc/<pid>/status`, reset after the warm-up, so it is the highest RSS during the 3 measured evaluations.

**CPU:** the candidate is lower in every run; the median falls by 41 %.

**Memory: inconclusive.** The candidate's median is 9 MiB (4 %) higher, but the ranges overlap (202 to 213 and 205 to 219 MiB). An extra pair with garbage-collection and native-memory logs showed the reverse order (209 and 208 MiB) and the same committed Java heap for both, 65,600 KB. In that pair the difference in committed native memory was a leftover of about 12 MB in the JVM's own working memory ("Arena Chunk"), not evaluation data. This makes JVM variation the likely cause, but five runs do not prove it.

## Bugs
- None.

## Security
- No findings. Authorization, fetching and logging are unchanged. Keys and signed reports are made when the tests run; none is committed.

## Automated Tests
- `./mvnw -B spotless:check verify`: green (core 310, server 292, conformance adapter 32, E2E module 11 tests that need no running service; coverage gates met).
- E2E against the runnable JAR: 20 tests green (`EvaluationE2eTest`, `BuildE2eTest`, `OpenTrustE2eTest`, `PolicyApiE2eTest`, `OpenApiDocumentE2eTest`). The remaining E2E classes and the run against the image are left to CI.
- New: 5 tests in `SinglePassEvaluationTest`, 1 in `RequestBuilderTest`.

## Screenshots
- None: the feature has no UI.
