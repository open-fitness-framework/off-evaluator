# QA Report: PROJ-7 Evaluation of Supplied Requests (#24)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** `d34f382` (plus this report)

## Result
**Production-ready:** Yes (B-1 fixed after the acceptance, see below)
- Acceptance criteria: 47 of 47 passed; edge cases 10 of 10 (AC-42 measured locally against the runnable JAR with a 600 MB heap; the same test runs against the image in CI)
- Bugs: Critical 0 · High 0 · Medium 0 (B-1 fixed) · Low 0

How it was tested: `./mvnw -B spotless:check verify` (163 server tests plus the core tests, enforcer, Error Prone + NullAway, coverage), the E2E suite `EvaluationE2eTest` against a locally started OVA (`java -Xmx600m -XX:+ExitOnOutOfMemoryError -jar …-all.jar serve`, the heap the image gets in its 1 GB container with `-XX:MaxRAMPercentage=60`), a local PostgreSQL 19, the test gateway and stub OFC of the E2E module and the mounted `deploy/test-definitions/`, plus manual calls with `curl`.

## Acceptance Criteria
- ✅ AC-1 to AC-4: definitions read once from `OVA_DEFINITIONS_DIR` (`*.json` directly in it, not starting with `.`); bad files, duplicates, large or unreadable files and a missing folder stop `ova serve` with exit code 2 and name the setting; unset means none (`DefinitionFolderTest`, `ServeEvaluationTest`).
- ✅ AC-5, AC-6: the §7.3 plug-in only for the Appendix A definition at its exact digest (`INVALID_VALUE`, `INCONCLUSIVE`); the same id with another digest is generic only (`AttributeCompletenessPluginTest`, E2E `thePluginFindsAnInvalidValue`).
- ✅ AC-7: one start line `ova serve: 2 supported assertion definitions, 1 with the built-in plug-in` (seen in the local run).
- ✅ AC-8 to AC-10: `GET /v1/definitions/supported` without sign-in: `200`, both test definitions sorted by `id` with `plugin` / `generic-only`, `Cache-Control: public, max-age=300` (curl, API and E2E tests).
- ✅ AC-11: `POST /v1/evaluations` without a token → `401 AUTHENTICATION_FAILED` (curl); without the role → `403` (API test).
- ✅ AC-12 to AC-15: raw JSON and multipart bodies with exact bytes; `400 INVALID_BODY`, `415 UNSUPPORTED_MEDIA_TYPE` (`EvaluationBodyTest`, API tests).
- ✅ AC-16, AC-17: pinned artifacts resolved through PROJ-6; invalid, oversized or extension-requiring requests resolve nothing (`EvaluationServiceTest`).
- ✅ AC-18 to AC-20: only the organisation's versions that are not retired are authorized; retired, unknown and other organisations' policies give `POLICY_UNAVAILABLE`; a store failure gives `503 STORE_UNAVAILABLE` (`StorePolicyAuthorityIntegrationTest`, `EvaluationServiceTest`, E2E).
- ✅ AC-21, AC-22: fresh `urn:uuid:` version 4 per call; `evaluator.id` from `OVA_EVALUATOR_ID`, version from the image.
- ✅ AC-23 to AC-25, EC-7: `decidedAt` rules, `422 EVALUATED_AT_IN_FUTURE`, `400 INVALID_DECIDED_AT`, `422 DECIDED_AT_BEFORE_EVALUATED_AT` (`EvaluationServiceTest.decidedAtRules`, API test).
- ✅ AC-26 to AC-29: `200` with exactly `decision`, `request`, `record` and `no-store`, also for error decisions; request pinned by the digest of the bytes received; deterministic whatever the order of the files.
- ✅ AC-30: `RESOURCE_LIMIT` decision with the two fixed limitations, every report `not-checked`, `resolution` `null`, for the deadline and for the configured total (new test `overTheConfiguredTotalGivesResourceLimit`).
- ✅ AC-31 to AC-36: report statuses `accepted`, `excluded`, `duplicate`, `irrelevant`, `not-checked`; policy state `authorized`, `retired`, `not-in-store`; definitions with `plugin`, `generic-only`, `unsupported`; the resolution record as JSON without URLs, tokens, file names or bytes.
- ✅ AC-37, AC-38: `413 REQUEST_TOO_LARGE` at the body limit and for more than 10,001 file parts; requests over 16 MiB give off-core's `RESOURCE_LIMIT`.
- ✅ AC-39, AC-40: the budget counts bodies, fetch bytes and resolved artifacts; waits in order of arrival up to 10 s, then `503 EVALUATION_CAPACITY` with `Retry-After: 5` (`ByteBudgetTest`, `FetcherAllowanceTest`, `ResolverAllowanceTest`, API test).
- ✅ AC-41: bad values stop `ova serve` with exit code 2 naming the setting, checked by hand: `OVA_EVALUATION_MAX_TOTAL_BYTES=1000` → "must be from 16777216 (16 MiB) to 268435456 (256 MiB)"; a total of 128 MiB with the default budget → "OVA_EVALUATION_MEMORY_BYTES must be at least OVA_EVALUATION_MAX_TOTAL_BYTES plus 16777216"; with a budget of 144 MiB the OVA starts.
- ✅ AC-42: 8 evaluations of about 60 MiB of trusted reports (4 × 15 MiB) and one of about 105 MiB (7 × 15 MiB) sent together; three runs, each: the large one `200` with the `RESOURCE_LIMIT` decision in about 0.1 s, one of the 8 `200` FIT after about 11 s, the other 7 `503 EVALUATION_CAPACITY`, `/livez` `200` throughout, no `OutOfMemoryError`. Measured heap: about 500 MB live while the 60 MiB evaluation runs, peaks close to the 600 MB limit, 3 to 4 full GCs per run. It fits, but with little room.
- ✅ AC-43: one log line per evaluation (`evaluationStatus`, `result`, error codes, reports, resolved bytes, duration) and the problem code for refused calls; no ids, organisation or content (API test, and the log of the local run).
- ✅ AC-44: `openapi.json` describes both paths, the content types, `decidedAt`, the answer and every new problem; it says the OVA stores no decision or request.
- ✅ AC-45, AC-46: E2E with the mounted definitions and keys made at test time; 1,000 supplied reports answered FIT in about 2.6 s.
- ✅ AC-47: `OVA_EVALUATION_MAX_TOTAL_BYTES` (default 64 MiB, 16 to 256 MiB) is used by the resolver and passed to off-core with `EvaluationLimits.withMaxTotalResolvedBytes`; an evaluation over it ends with `RESOURCE_LIMIT` before it asks the budget for more than the total, so it never waits (`TotalGuardTest`, `ResolverAllowanceTest.overTheTotalTheResolutionDoesNotWaitForRoom`, E2E AC-42).

## Edge Cases
- ✅ EC-1, EC-2: no versions or another organisation's policy → `POLICY_UNAVAILABLE`, `not-in-store`.
- ✅ EC-3: a report pinned twice → `duplicate` with `duplicateOf`.
- ✅ EC-4: same payload `id` from two issuers → status per trace entries (`EvaluationRecordsTest`).
- ✅ EC-5: files supplied twice → used once or both listed as unused.
- ✅ EC-6: a connection closed while the body is read ends the call at once and releases the bytes. A connection closed later is noticed within 100 ms: the evaluation is interrupted, its fetches are cancelled (the OFC sees the download aborted), its bytes go back, and one info line `evaluation cancelled reason=caller-closed` is logged, nothing at warn or error (`EvaluationDisconnectTest`, against the real server with a slow OFC; the same test without the watch times out).
- ✅ EC-7: `decidedAt` given twice → `400 INVALID_DECIDED_AT`.
- ✅ EC-8: a definition missing from the folder → `UNSUPPORTED_DEFINITION` and `unsupported` in the record.
- ✅ EC-9: documented in `docs/operations.md` (one folder for all instances); not checked by the OVA, as the spec says.
- ✅ EC-10: chunked bodies are counted against the limit and budget as they arrive.

## Bugs
- **B-1 (Medium, fixed after the acceptance, finding F-1):** once the body was read, the OVA did not notice that the caller closed the connection, so the fetches ran on and the bytes stayed held until the evaluation ended; the next caller could get `503 EVALUATION_CAPACITY`. · Cause: Jetty 12 reports no client close while the handler is not reading. · Fix: the evaluation runs on its own thread and the handler checks the connection every 100 ms with a non-blocking read; a closed connection interrupts the evaluation (fetches cancelled, budget wait ended) and its bytes go back when its thread ends. A pipelined request after the body ends the check and the answer then closes the connection. · Test: `EvaluationDisconnectTest` (cancel and release within seconds while the OFC still sends; a watched evaluation keeps a keep-alive connection usable).

## Security
- No findings. The definitions listing is the only public endpoint and serves no documents; evaluations need the gateway token and role. Policies only come from the caller's organisation in the store. Log lines of the local runs hold no token, organisation, ids, URLs with queries or content. Keys and signed reports in tests are generated at test time.
- Resource exhaustion: the per-evaluation total (64 MiB), the instance budget (80 MiB) and the body limit bound the bytes an evaluation and an instance hold; the heap off-core needs is several times these bytes (see AC-42).

## Automated Tests
- Unit and integration: `./mvnw -B verify` green (new: `TotalGuardTest`, `ResolverAllowanceTest` total cases, `EvaluationServiceTest.overTheConfiguredTotalGivesResourceLimit`, settings tests for `OVA_EVALUATION_MAX_TOTAL_BYTES`).
- E2E: `EvaluationE2eTest` (8 tests) green against a local OVA with a 600 MB heap; the CI run of the PR runs it against the image.

## Screenshots
None: the feature has no UI.
