# QA Report: PROJ-11 Request building through OFC discovery (#53)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11 · **Commit:** `579a97d` (plus this report)

## Result
**Production-ready:** Yes
- Acceptance criteria: 38 of 38 passed (AC-37 measured locally; the E2E check of AC-36 and AC-37 runs in CI, there is no Docker in the factory container)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0 (one bug found during the build and fixed, see below)

## Acceptance Criteria
- ✅ AC-1: sign-in and role `ova:evaluate` as for `POST /v1/evaluations`; `AUTHENTICATION_FAILED` and `ROLE_MISSING` without asking the OFC (`BuildApiTest.ac1…`).
- ✅ AC-2: `415` for another media type, `413` above 1 MiB (also with `Expect: 100-continue`), `400 INVALID_BODY` for a body that is not a JSON object (`BuildApiTest.ac2…`, `BuildBodyReaderTest`).
- ✅ AC-3: every issue with pointer and code as `422 BUILD_INVALID` (`BuildBodyReaderTest`, `BuildApiTest.ac3…`).
- ✅ AC-4: defaults `urn:uuid:` (v4, lowercase), `evaluatedAt` truncated to seconds, scope `whole` (`BuildBodyReaderTest`).
- ✅ AC-5: `INVALID_DECIDED_AT`, `DECIDED_AT_BEFORE_EVALUATED_AT`, `EVALUATED_AT_IN_FUTURE` before the OFC is asked (`BuildApiTest.ac5…`, `RequestBuilderTest.refusalsBeforeTheOfcIsAsked`).
- ✅ AC-6: `503 OFC_NOT_CONFIGURED` without `Retry-After` (`BuildApiTest.ac6…`).
- ✅ AC-7: newest version not retired by `id` alone; none → `422 POLICY_NOT_FOUND` (`BuildApiTest.ac7ToAc8…`, `BuildPoliciesIntegrationTest`).
- ✅ AC-8: by `id` and digest; another organisation's version → `POLICY_NOT_FOUND`; retired → `422 POLICY_RETIRED`; the OFC is not asked.
- ✅ AC-9: authorized policies are the organisation's versions that are not retired (the PROJ-7 authority, unchanged; the re-run of AC-25 decides the same).
- ✅ AC-10: profile by `id` and digest through PROJ-6's sources; `PROFILE_NOT_FOUND` with every source asked (`sources` and detail) (`RequestBuilderTest`, `BuildApiTest.ac10…`).
- ✅ AC-11: profiles by purpose over every page; none → `PROFILE_NOT_FOUND`, several → `PROFILE_AMBIGUOUS` with `versions` (`RequestBuilderTest`, `BuildApiTest.ac11…`).
- ✅ AC-12: a profile off-core refuses → `BUILD_INVALID` with pointers under `/profile` (`RequestBuilderTest`, `BuildApiTest.ac12…`).
- ✅ AC-13: every page at the base URL with `withdrawn=include&limit=1000` and the cursor from `next`, never `next` itself (`RequestBuilderTest.readsEveryPage…`, `cursorsAreTakenFromNextLinksOnly`).
- ✅ AC-14: withdrawn, equivocating and all other listed reports pinned; later `validFrom` left out and counted (`RequestBuilderTest.withdrawnAndEquivocating…`).
- ✅ AC-15: absolute `href` kept, root-relative appended to the base URL; sorted by digest, a duplicate digest pinned once (`RequestBuilderTest.anAbsoluteHref…`, `BuildApiTest`).
- ✅ AC-16: the builder fetches no report bytes; the evaluation resolves them (PROJ-6).
- ✅ AC-17: more than 10,000 reports stop the search; `200` with `RESOURCE_LIMIT` and the stopped line (`RequestBuilderTest.moreThanTenThousand…`).
- ✅ AC-18: any failing page → `503 OFC_UNAVAILABLE` with `Retry-After: 10`, no decision (`RequestBuilderTest.aFailingPage…`, `BuildApiTest.ac18…`).
- ✅ AC-19: one deadline; passing during discovery → `OFC_UNAVAILABLE`, during resolution → `RESOURCE_LIMIT` with the discovery line and "No revocation channel was checked."; page bytes held in the budget and given back (`RequestBuilderTest`).
- ✅ AC-20: all request members, JCS bytes, `decision.request` digest (`RequestBuilderTest`).
- ✅ AC-21: the discovery line is the first line of `limitations` (both wordings).
- ✅ AC-22: `200`, `Cache-Control: no-store`, exactly `decision`, `request`, `record` (`BuildApiTest`, validated against `openapi.yaml`).
- ✅ AC-23: PROJ-7's record plus `discovery`.
- ✅ AC-24: `discovery.profile` and `discovery.reports` with all counters (`BuildApiTest`).
- ✅ AC-25: the returned request posted to `POST /v1/evaluations` gives the same result (`BuildApiTest`, `RequestBuilderTest.theReturnedRequestReRuns…`; E2E in CI).
- ✅ AC-26: same bytes whatever the listing order (`RequestBuilderTest.readsEveryPage…IgnoresTheListingOrder`).
- ✅ AC-27: input rules; `trustPolicy` in the input, no or two `--policy`, not an object → exit `2` (`BuildAndEvaluateCommandTest.ac27…`).
- ✅ AC-28: `--ofc`, else `OVA_OFC_BASE_URL`; neither → exit `2` (`BuildAndEvaluateCommandTest.ac28…`).
- ✅ AC-29: the policy file is pinned and the only authorized policy; an invalid file → exit `2` without its content on stderr.
- ✅ AC-30: `--json` with `decision`, `request`, `record`; text summary with a discovery line; `--decided-at`, `--definitions`, `--fail-unless-fit`.
- ✅ AC-31: exit codes `0`, `1` (code and every line on stderr, nothing on stdout), `2`, `3`, `4` (`BuildAndEvaluateCommandTest.ac31…`).
- ✅ AC-32: `ova --help` lists `build-and-evaluate` and the exit code `3` text; the command's help lists every option, its exit codes and an example.
- ✅ AC-33: `evaluation.decided` with `kind` `built`; `discovery.searched` / `discovery.failed` without ids, asset ids or URLs; `build.refused` with the code; all in the event catalogue (the catalogue extension fails any test that logs outside it).
- ✅ AC-34: `ova_discovery_searches_total{target,result}` counted per page (`BuildApiTest`); `X-Request-Id` on every search and fetch (`RequestBuilderTest`).
- ✅ AC-35: `openapi.yaml` describes the route, body, `decidedAt`, the `200` with `record.discovery`, every problem, and that nothing is stored; every answer in the tests is validated against it.
- ✅ AC-36: the in-process stub OFC tests list above; the E2E tests (`BuildE2eTest`: FIT build by purpose, re-run, OFC stopped, `ova build-and-evaluate` from the image) compile here and run in CI.
- ✅ AC-37: see "Measured Limits".
- ✅ AC-38: `docs/operations.md` names `OFC_PUBLIC_BASE_URL` for the combined deployment and lists `ova build-and-evaluate` with its settings.

## Edge Cases
- ✅ EC-1: no listed report → empty `reportResources`, a decision that is not FIT, `listed`/`pinned` `0` (`BuildApiTest.ec1…`).
- ✅ EC-2: every report not yet valid → as EC-1 with `notYetValid` (`RequestBuilderTest`).
- ✅ EC-3: an asset id over 2,048 characters → `BUILD_INVALID` without asking the OFC (`BuildApiTest.ec3…`).
- ✅ EC-4: each page is read once; whatever a page lists is pinned, nothing else is an error (by construction of the paging).
- ✅ EC-5: a deleted report is resolved by PROJ-6 (`410`) and excluded with `REPORT_UNAVAILABLE` (unchanged PROJ-6 path; the builder does not fetch reports).
- ✅ EC-6: profile listed but gone → `PROFILE_NOT_FOUND` with each answer (`RequestBuilderTest.aDeletedProfile…`).
- ✅ EC-7: `--decided-at` earlier than the search time is allowed (`BuildAndEvaluateCommandTest.ac30AFitBuildByPurposeAsJson`: decided 12:00:05Z, searched 12:00:05.600Z).
- ✅ EC-8: a withdrawn-from-search profile is not listed → `PROFILE_NOT_FOUND`; by `id` and digest it builds.
- ✅ EC-9: an `href` that does not become absolute → `503 OFC_UNAVAILABLE` (`RequestBuilderTest.aFailingPage…`).
- ✅ EC-10: another scope is passed on and off-core decides (`RequestBuilderTest.anotherScopeIsPassedOn…`).

## Measured Limits
- ✅ AC-37: **2.1–3.2 s at 1,000 reports** (limit 15 s). Method: an integration harness of the server (Javalin, embedded PostgreSQL, the in-process stub OFC on loopback, default byte budget 80 MiB) with 1,000 reports signed at test time by the trusted issuer, about 4 KiB each (larger than the spec's 2 KiB), listed in one page; time from sending `POST /v1/evaluations:build` to the last byte of the answer, 5 runs: 3,228 ms (cold), 2,272, 2,252, 2,147, 2,113 ms; every run `200`, `listed` and `pinned` 1,000, result FIT. The same check against the image (`BuildE2eTest.ac37…`, 1,000 reports of about 2 KiB) runs in the CI E2E job; it could not run here (no Docker).

## Bugs
- Fixed during the build (was Medium): a body over 1 MiB sent with `Expect: 100-continue` could end in a broken connection instead of `413`, because the body stream was opened (which sends `100 Continue`) before the length check. `BuildApi` now checks `Content-Length` first. The same order exists in `POST /v1/evaluations` (PROJ-7); not changed here.

## Security
- No findings. Organisations stay apart: a policy of another organisation is `POLICY_NOT_FOUND` (tested). Policies never come from the body or the OFC. Every OFC page goes through the one fetcher with the Section 13 controls; follow-up pages are built from the configured base URL and the cursor, never from a link in an answer. Logs and metrics carry no asset ids, URLs, query strings or content (tested on `discovery.*` and `build.refused`). The CLI prints no file or policy content on stderr. Test keys are generated at test time; nothing key-like is committed.

## Automated Tests
- `./mvnw -B spotless:check` and `./mvnw -B verify`: green (core 277, server 279, conformance adapter 32 tests; coverage gates met).
- New: `RequestBuilderTest` (22), `BuildBodyReaderTest`, `BuildPoliciesIntegrationTest`, `BuildApiTest` (13), `BuildAndEvaluateCommandTest` (9); E2E `BuildE2eTest` (4, runs in CI).

## Screenshots
- None: the feature has no UI.
