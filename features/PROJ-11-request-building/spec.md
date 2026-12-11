# PROJ-11: Request building through OFC discovery

**Status:** Planned
**Type:** Product
**Created:** 2026-12-10

## Dependencies
- open-fitness-framework/off-core: PROJ-19 "Caller-stated evidence set": `Evaluator.evaluate` and PROJ-18's combined call take an optional evidence-set statement from the caller, which replaces "Submitted-only evidence set; no discovery was performed." as the first line of `limitations`, in completed and error decisions (own spec in that repo, merged in off-core#93; needs a released version that the OVA then uses)
- PROJ-2 (CI and test environment): the E2E run and its stub OFC at `e2e-ofc.test`
- PROJ-4 (trust policy store): the newest version of a policy (PROJ-4 AC-14), retired versions
- PROJ-5 (gateway authentication and policy API): sign-in, the role `ova:evaluate`, problem details
- PROJ-6 (resolvers): the sources, the one fetcher with the Section 13 controls, `OVA_OFC_BASE_URL`, `OVA_RESOLVE_DEADLINE`
- PROJ-7 (evaluation): the evaluation of a request, `decidedAt` and `evaluatedAt` rules, the answer with `decision`, `request` and `record`, the memory budget and `RESOURCE_LIMIT`
- PROJ-9 (CLI evaluation): `ova evaluate`, whose options, output and exit codes `ova build-and-evaluate` shares
- PROJ-13 (observability): the event catalogue, the metrics with `kind`, `X-Request-Id` forwarded to the OFC
- PROJ-15 (policy CLI): exit code `3` in `ova --help`, which this feature widens

## User Stories
- As an agent that has to decide whether a dataset is fit for a purpose I want to name the snapshot, the purpose and my organisation's policy, and get a decision on all evidence the catalogue holds, so that I do not have to find and pin reports myself.
- As a data consumer's CI pipeline I want to build and evaluate from the command line with my policy as a file, without a running OVA or a gateway token, so that a pipeline step can stop on a dataset that is not fit.
- As a caller I want the built request returned and the discovery stated in the decision, so that I can re-run exactly the same evaluation later and nobody mistakes the evidence set for more than what was searched.
- As a caller who names a purpose that several profile versions serve I want every version listed instead of one chosen for me, so that I pin the one I mean.
- As a policy owner I want the newest version of our policy used when a caller names only its id, so that callers need no change when we publish or retire a version.

## Out of Scope
- The off-core change itself (off-core PROJ-19, built and released there).
- Open trust (`trust: "open"`): PROJ-12.
- The OFC example environment and the specification's examples: PROJ-14.
- Discovery in any source but the OFC (mirrors and `id` locations have no search; they still serve bytes during resolution), and searches by snapshot, profile, issuer or definition.
- Choosing among several profile versions; natural-language purposes.
- Supplied files in a build call (multipart) and `--file` in `ova build-and-evaluate`; fully offline use is `ova evaluate`.
- A per-organisation default policy.
- Storing built requests or decisions; decision signing; E5 `verificationResources`.
- `ova build-and-evaluate` as a client of a running OVA's API.
- The route `POST /v1/evaluations:build` in `off-gateway` (a follow-up there, listed in the PRD).
- The conformance adapter (unchanged).

## Acceptance Criteria

### Calling a build
- [ ] AC-1: Given `POST /v1/evaluations:build`, then sign-in works as for `POST /v1/evaluations` (PROJ-7 AC-11, role `ova:evaluate`); in none of the refusals is the body read or the OFC asked.
- [ ] AC-2: Given a content type other than `application/json` (parameters such as `charset` allowed), then the answer is `415 UNSUPPORTED_MEDIA_TYPE`; a body larger than 1 MiB → `413 REQUEST_TOO_LARGE`; a body that is not a JSON object → `400 INVALID_BODY`.
- [ ] AC-3: Given a body, then its members are `subject` (required, an asset binding as in §4.4), exactly one of `profile` (`id` and `digest`) and `purpose` (an absolute URI), `trustPolicy` (required, `id` and optionally `digest`), and optionally `scope`, `evaluatedAt` and `id`. A missing required member, both or neither of `profile` and `purpose`, any other member, or a member of the wrong form → `422 BUILD_INVALID`, listing every issue with its JSON pointer and code.
- [ ] AC-4: Given `id`, `evaluatedAt` or `scope` is absent, then the request's `id` is a fresh `urn:uuid:` (UUID version 4, lowercase), `evaluatedAt` the current time truncated to whole seconds, and `scope` `{"kind": "whole"}`.
- [ ] AC-5: Given a build, then `decidedAt` and the check of a future `evaluatedAt` follow PROJ-7 AC-23 to AC-25, with `evaluatedAt` taken from the body (or its default); a refusal there is answered before the OFC is asked.
- [ ] AC-6: Given `OVA_OFC_BASE_URL` is not set, then a build that passes AC-1 to AC-5 is answered `503 OFC_NOT_CONFIGURED` without `Retry-After`.

### Trust policy
- [ ] AC-7: Given `trustPolicy` with `id` alone, then the request pins the newest version of that policy in the caller's organisation that is not retired (PROJ-4 AC-14); given none exists, then the answer is `422 POLICY_NOT_FOUND`.
- [ ] AC-8: Given `trustPolicy` with `id` and `digest`, then the request pins that version of the caller's organisation; given the organisation holds no such version (also when another organisation does), then `422 POLICY_NOT_FOUND`; given the version is retired, then `422 POLICY_RETIRED`. Neither answer says anything about other organisations.
- [ ] AC-9: Given a build that reaches evaluation, then the authorized policies are the caller organisation's versions that are not retired, as in PROJ-7 AC-18.

### Profile
- [ ] AC-10: Given `profile` (`id` and `digest`), then the profile's bytes are resolved through PROJ-6's sources (the OFC by digest, mirrors, `id` locations) with the digest checked; given no source holds them, then `422 PROFILE_NOT_FOUND`, whose detail lists each source asked and its answer; given the OFC could not be asked and no other source holds them, then `503 OFC_UNAVAILABLE`.
- [ ] AC-11: Given `purpose`, then the OVA reads every page of `GET <OVA_OFC_BASE_URL>v1/profiles?purpose=<purpose>` (profiles withdrawn from search are not listed); given exactly one profile, then the request pins it (its `id` and listed `digest`, bytes resolved as in AC-10); given none, then `422 PROFILE_NOT_FOUND`; given more than one, then `422 PROFILE_AMBIGUOUS` with `versions`: every listed profile with `id`, `version` and `digest`, sorted by `id`, then by digest value. The OVA never chooses a version.
- [ ] AC-12: Given profile bytes that off-core does not read as a valid `FitnessProfile`, or a built request that off-core's `EvaluationRequest` reading refuses (e.g. an invalid subject, scope, `id` or `evaluatedAt`), then `422 BUILD_INVALID` with off-core's violations: pointers into the request, or prefixed `/profile` for the profile's.

### Report discovery
- [ ] AC-13: Given a build, then the OVA reads every page of `GET <OVA_OFC_BASE_URL>v1/reports?assetId=<subject.assetId>&withdrawn=include&limit=1000`; each following page is asked at `OVA_OFC_BASE_URL` with the `cursor` of the previous page's `next`, never at another host or path.
- [ ] AC-14: Given the listed reports, then the request pins every one whose `validFrom` is at or before `evaluatedAt`, and no other filter applies: negative, withdrawn, expired and equivocating reports and reports about other snapshots or representations of the asset are pinned. Reports with a later `validFrom` are left out and counted (AC-24).
- [ ] AC-15: Given a pinned report, then its entry in `reportResources` has as `id` the listed `href` when it is absolute, and `OVA_OFC_BASE_URL` followed by the `href` without its leading `/` when it is root-relative (the OFC's `href`s are relative to its own root, which the base URL points to, path prefix included), and as `digest` the listed digest; `reportResources` is sorted by digest value, and a digest listed more than once is pinned once.
- [ ] AC-16: Given the builder, then it does not fetch report bytes; the evaluation resolves every pinned report as for a supplied request (PROJ-6), so a listed digest the bytes do not match ends as PROJ-6 and off-core decide (e.g. `REPORT_UNAVAILABLE`).
- [ ] AC-17: Given more than 10,000 reports to pin, then the OVA stops reading pages, and the answer is `200` with a decision that is an evaluation error with `RESOURCE_LIMIT` as off-core gives it for more than 10,000 `reportResources`; the request pins the reports read so far, and the discovery line says that the search stopped (AC-21).
- [ ] AC-18: Given the OFC fails on any page of AC-11 or AC-13 (no connection, timeout, a status other than `200`, a redirect, a body that is not a valid page, a page larger than 16 MiB), then the answer is `503 OFC_UNAVAILABLE` with `Retry-After`, and there is no decision; a build never evaluates a partial set.
- [ ] AC-19: Given `OVA_RESOLVE_DEADLINE`, then discovery and resolution share it: when it passes during discovery, the answer is `503 OFC_UNAVAILABLE`; when it passes during resolution, the decision is `RESOURCE_LIMIT` as in PROJ-7. The `RESOURCE_LIMIT` decision the OVA writes itself (PROJ-7 AC-30: too many bytes in all, or the deadline) has as `limitations` the discovery line of AC-21 followed by "No revocation channel was checked.", never the submitted-only line. The bytes of listing pages count toward `OVA_EVALUATION_MEMORY_BYTES` while they are read, as fetches do (PROJ-7 AC-39).

### Request, evaluation and answer
- [ ] AC-20: Given a build that reaches evaluation, then the request has `specVersion`, `type`, `id`, `subject`, `scope`, `purpose` (the profile's `purpose.id`), `profile`, `trustPolicy`, `evaluatedAt`, `reportResources` and `requiredExtensions` (the profile's declarations followed by the policy's further ones, absent when both are empty); the OVA builds it without the report bytes, which only the evaluation resolves (AC-16); its bytes are its JCS form (RFC 8785), and `decision.request` has the request's `id` and the SHA-256 of these bytes.
- [ ] AC-21: Given the evaluation, then it runs as PROJ-7 evaluates a supplied request without supplied files, and passes off-core the discovery line, which becomes the first line of `limitations`: "Evidence set discovered by the evaluator: every report the deployment's OFF Catalogue listed for assetId <assetId> at <searchedAt>, withdrawn reports included, with validFrom at or before evaluatedAt; no other source was searched." `<searchedAt>` is the time the first report page was asked, as in §4.2 (whole seconds). When AC-17 stopped the search, the line instead ends: "…; the search stopped after more than 10,000 reports."
- [ ] AC-22: Given a decision (also an evaluation error), then the answer is `200` `application/json` with `Cache-Control: no-store` and exactly `decision`, `request` (the built request as JSON) and `record`.
- [ ] AC-23: Given the record, then it is PROJ-7's evaluation record for the built request plus `discovery`.
- [ ] AC-24: Given `record.discovery`, then it has `profile` (`{"by": "pinned"}`, or `{"by": "purpose", "purpose": …}`) and `reports` with `assetId`, `withdrawn` (`include`), `searchedAt`, `pages`, `listed`, `pinned`, `notYetValid` (listed and left out by AC-14), `withdrawnPinned` (pinned reports the OFC lists as withdrawn) and `stopped` (AC-17).
- [ ] AC-25: Given the returned `request` serialized with JCS, when it is posted to `POST /v1/evaluations` by the same organisation with the same OFC content, store and supported definitions, then the decision equals the built one except `id`, `decidedAt` and the first line of `limitations` ("Submitted-only evidence set; no discovery was performed.").
- [ ] AC-26: Given two builds with the same body (including `id` and `evaluatedAt`), OFC content, store and supported definitions, then the two requests have the same bytes, whatever order the OFC lists the reports in, and the decisions are equal except `id`, `decidedAt` and `<searchedAt>` in the discovery line.

### `ova build-and-evaluate`
- [ ] AC-27: Given `ova build-and-evaluate --input <file> --policy <file>`, then the input file holds the members of AC-3 without `trustPolicy`, with the rules and defaults of AC-3 to AC-5; `trustPolicy` in the input, no `--policy` or more than one, or an input that is not a JSON object → exit `2`.
- [ ] AC-28: Given the command, then the OFC is `--ofc <url>`, else `OVA_OFC_BASE_URL`, with the rules of PROJ-6 AC-1; neither → exit `2`. The fetch settings (`OVA_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_CA_FILE`, `OVA_FETCH_TIMEOUT`, `OVA_FETCH_PARALLELISM`, `OVA_RESOLVE_DEADLINE`, `OVA_FETCH_MIRRORS`, `OVA_FETCH_ID_PREFIXES`) apply as in `ova serve`; it uses no database and no gateway.
- [ ] AC-29: Given `--policy`, then the request pins that file (its `id` and the SHA-256 of its bytes) and it is the only authorized policy; a file that is not a valid trust policy → exit `2`, as in `ova evaluate`.
- [ ] AC-30: Given a build, then discovery, the request, the discovery line and the record are as in AC-10 to AC-26; `--definitions`, `--decided-at`, `--json` (one object with `decision`, `request` and `record`) and `--fail-unless-fit` work as in `ova evaluate`; results go to stdout and messages to stderr.
- [ ] AC-31: Given the command, then the exit code is `0` for a decision (also an evaluation error), `1` for a refusal of AC-3 to AC-5 or AC-10 to AC-12 (the code and every listed issue or version on stderr, nothing on stdout), `2` for a usage or configuration error, `3` when the OFC could not be reached (AC-18, AC-19), and `4` with `--fail-unless-fit` when the result is not FIT.
- [ ] AC-32: Given `ova --help`, then it lists `build-and-evaluate`, and exit code `3` reads "A service (the OVA or the OFC) could not be reached."; the command's help lists every option with one line each, its exit codes and one example.

### Observability
- [ ] AC-33: Given a build, then the evaluation's event and metrics have `kind` `built`; a discovery event has `pages`, `listed`, `pinned`, `notYetValid`, `stopped` and `durationMs` (no ids, asset ids or URLs); refusals log their problem code. The events are in the event catalogue, the problem codes of this feature in the problem catalogue.
- [ ] AC-34: Given metrics are on, then `ova_discovery_searches_total` (`target`: `profiles`, `reports`; `result`) counts every search page asked, and `X-Request-Id` is sent with every search and fetch to the OFC, as in PROJ-13 AC-9.

### API description, tests and limits
- [ ] AC-35: Given `openapi.yaml`, then it describes `POST /v1/evaluations:build`: the body, the `decidedAt` query parameter, the `200` answer with `record.discovery`, and every problem of this feature; it says that the OVA stores no request or decision.
- [ ] AC-36: Given the tests, then integration tests with an in-process stub OFC cover: a build by profile `id` and `digest`; `PROFILE_AMBIGUOUS` and `PROFILE_NOT_FOUND`; a policy named by `id` alone and a retired version (`POLICY_RETIRED`); a withdrawn report and an equivocating pair, both pinned (`REPORT_ID_EQUIVOCATION` in the decision); a report with `validFrom` after `evaluatedAt` left out; reports over more than one page. The E2E tests in CI, with the stub OFC at `e2e-ofc.test` also answering `/v1/profiles` and `/v1/reports`, cover: a FIT build by purpose; the re-run of AC-25; the OFC stopped (`503 OFC_UNAVAILABLE`); and `ova build-and-evaluate` from the image.
- [ ] AC-37: Given the E2E environment and a build that finds 1,000 reports of about 2 KiB each from a trusted issuer at the stub OFC, then the answer arrives within 15 s (measured from sending the call to the last byte of the answer).
- [ ] AC-38: Given `docs/operations.md`, then it says that the combined deployment sets the OFC's `OFC_PUBLIC_BASE_URL`, so that report ids in built requests are public URLs, and lists `ova build-and-evaluate` with its settings among the CLI settings.

## Edge Cases
- EC-1: The OFC lists no report for the asset → the request has an empty `reportResources`, the decision is what off-core gives (e.g. NOT_ASSESSABLE), with the discovery line; `listed` and `pinned` are `0`.
- EC-2: Every listed report has `validFrom` after `evaluatedAt` → as EC-1, with `notYetValid` counting them.
- EC-3: `subject.assetId` longer than 2048 characters (the OFC's search limit) → `422 BUILD_INVALID`, without asking the OFC.
- EC-4: A report stored at the OFC while its pages are read → pinned or not depending on whether a page lists it; never an error.
- EC-5: A listed report is deleted from the OFC for a legal reason before it is resolved → `410`, noted by PROJ-6; the report is excluded with `REPORT_UNAVAILABLE`.
- EC-6: The profile found by purpose is listed but its bytes are gone (`410`) → `422 PROFILE_NOT_FOUND` with the answer of each source.
- EC-7: A caller-set `decidedAt` earlier than `searchedAt` → allowed; the discovery line states the real search time.
- EC-8: The only profile with that purpose is withdrawn from search → `422 PROFILE_NOT_FOUND`; the same profile by `id` and `digest` still builds.
- EC-9: An `href` that does not become an absolute URL → the page is not valid: `503 OFC_UNAVAILABLE`.
- EC-10: A scope other than `{"kind": "whole"}` → passed on; off-core decides (e.g. `INVALID_REQUEST` or `UNSUPPORTED_EXTENSION`), as for a supplied request.

## Load and limits
- **Expected load:** an asset has from none to a few hundred reports; at most 10,000 are evaluated (10 listing pages of 1,000). Builds are fewer than supplied evaluations but each costs one or more searches plus the fetches of PROJ-7.
- **Limits:** 1,000 reports within 15 s (AC-37); off-core's 10,000 reports (AC-17); `OVA_RESOLVE_DEADLINE` for discovery and resolution together (AC-19); listing pages within the memory budget (AC-19), at most 16 MiB each (AC-18).

## Technical Constraints
- None.

## Open Questions
- [ ] _none_

## Product Decisions
- **The discovery line comes from off-core PROJ-19, the caller-stated evidence set** (2026-12-10): off-core's evaluation takes the caller's evidence-set statement, so the decision comes whole from off-core and any OFF tool that discovers evidence states it the same way; PROJ-11 is built once a released off-core contains it.
  - Rejected: the OVA replacing off-core's first line itself, because the OVA would depend on the wording and position of off-core's fixed lines and the PRD constraint would have to change, although it would have unblocked PROJ-11, PROJ-12 and PROJ-14 at once.
- **A policy by `id` alone means its newest version that is not retired; `id` and `digest` pin an exact one** (2026-12-10): callers need no change when a version is published or retired, and the returned request pins the digest, so the decision stays reproducible.
  - Rejected: `id` and `digest` only, because callers would look up the current digest before every build.
- **A pinned report's `id` is the OFC's byte URL** (2026-12-10): unique per digest, so equivocating variants are pinned side by side (§9 forbids one `id` with two digests), and fetchable by anyone who reaches that OFC; credential ids still appear in the traces.
  - Rejected: the credential `id`, because equivocating variants share it and the build would fail or drop one (a partial set).
  - Rejected: an `ni:` content URI (RFC 6920), because it names no place to fetch the report.
- **Call shape and refusals** (2026-12-10): one JSON body (`subject`, `profile` or `purpose`, `trustPolicy`, optional `scope`, `evaluatedAt`, `id`), unknown members refused so that typos are not ignored; refusals without a decision (`400`, `422`, `503`) for everything that prevents a complete request, evaluation errors as decisions as for supplied requests.
- **Purpose lookups skip profiles withdrawn from search** (2026-12-10): a publisher's withdrawal is respected when the OVA finds a profile for someone; an exact `id` and `digest` still builds.
- **Discovery pins everything the OFC lists for the asset up to `evaluatedAt`** (2026-12-10): the search is by asset, not snapshot (the INSPIRE example pins reports on an earlier snapshot); only the `validFrom` cut applies, because a report not yet valid at `evaluatedAt` did not exist for that evaluation; off-core decides everything else. The builder pins listed digests and lets the evaluation fetch and verify the bytes.
- **The built request is sorted by digest and pinned as JCS bytes; the record gets `discovery`** (2026-12-10): the request does not depend on the OFC's listing order, a caller can reproduce its digest, and the counts show what the search found and left out.
- **The discovery line names no catalogue URL** (2026-12-10): the OVA may reach the OFC at an internal address; the report ids name the public OFC.
- **The OVA assembles the request itself with off-core's readers** (2026-12-11, pre-check of the handover): off-core's `RequestAssembler` needs the report bytes, which the builder does not fetch (AC-16); the profile and policy are read with `FitnessProfile.read` and `TrustPolicy.read`, the request is checked with `EvaluationRequest.read`, and `requiredExtensions` follows the assembler's rule.
- **A root-relative `href` is appended to `OVA_OFC_BASE_URL`** (2026-12-11, pre-check of the handover): resolving it as a URL reference would drop a path prefix such as `/ofc/` and give ids that point nowhere.
- **The OVA's own `RESOURCE_LIMIT` decision of a built request starts with the discovery line** (2026-12-10, after off-core PROJ-19 was specified): that decision is written by the OVA without off-core (PROJ-7 AC-30), and its first line must not claim a submitted-only set for a request the OVA discovered.
- **More than 10,000 reports is a `RESOURCE_LIMIT` decision, and the search stops there** (2026-12-10): off-core cannot evaluate more, the caller gets a decision as for a supplied request, and reading every page of a very large asset would cost time and memory for nothing.
- **`ova build-and-evaluate` runs locally, like `ova evaluate`** (2026-12-10): CI pipelines and agents get a built decision without a running OVA or a gateway token; the policy is the user's own file, which PROJ-9 already accepts.
  - Rejected: a client of a running OVA's API, because it needs a reachable OVA and a token; it can be added later as an option.
- **CLI options and exit codes** (2026-12-10): `--input` holds the API body without `trustPolicy`, exactly one `--policy`, `--ofc` or `OVA_OFC_BASE_URL`; exit `1` for refusals, `3` widened to "a service (the OVA or the OFC) could not be reached"; no `--file`, because a build always discovers.
- **Limits, observability and tests** (2026-12-10): one deadline for discovery and resolution, pages within the memory budget; `kind` `built`, a discovery event and a search counter; the OFC example environment stays PROJ-14's.
- **Edge cases of discovery are integration tests; E2E keeps one of each contact with the image** (2026-12-10, cost-driver review): the cases are logic that the in-process stub OFC proves as well; E2E keeps a FIT build by purpose, the re-run, the OFC stopped and the CLI.
  - Rejected: every case in E2E against the image (by `id` and `digest`, ambiguity, not found, policy by `id` and retired, withdrawn and equivocating reports, the time cut), because the stub OFC in the E2E run would have to emulate all of it; given up is image-level proof of these cases over real HTTP.

## Accepted cost drivers
- AC-27 to AC-32 "`ova build-and-evaluate` runs locally" (notable): discovery, the fetcher and the resolvers configured from options and the environment, tested from the image; kept, because CI pipelines and agents get a built decision without a running OVA or a token (2026-12-10).
- AC-17 "more than 10,000 reports is a `RESOURCE_LIMIT` decision" (notable): a path that stops discovery midway and a second wording of the discovery line; kept, because the caller gets a decision as for a supplied request with too many reports, and the briefing calls this case a `RESOURCE_LIMIT` error (2026-12-10).
- AC-37 "1,000 reports within 15 s" (notable): may need tuning of paging and fetches before the PR passes; kept, because builds are what agents wait on and a regression would otherwise show only in the combined deployment (2026-12-10).
