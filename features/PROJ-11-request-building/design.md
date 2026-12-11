# Design: PROJ-11 Request building through OFC discovery

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- build                              new package (named in docs/stack.md)
|   +-- Build body reader              reads the JSON body of a build (AC-3, AC-4, EC-3): strict JSON,
|   |                                  the allowed members and their form, every issue with pointer and
|   |                                  code; fills in id (urn:uuid v4), evaluatedAt (now, whole seconds)
|   |                                  and scope {"kind": "whole"}; the CLI reads its input the same way,
|   |                                  without trustPolicy (AC-27)
|   +-- Build policies                 the trust policy named by the caller (AC-7, AC-8, AC-29):
|   |                                  store version by id (newest not retired) or by id + digest
|   |                                  (POLICY_NOT_FOUND / POLICY_RETIRED), or the one CLI policy file
|   +-- OFC discovery                  reads listing pages of the OFC through the one fetcher (AC-11,
|   |                                  AC-13, AC-18, AC-19, AC-34): profiles by purpose, reports by
|   |                                  assetId with withdrawn=include and limit=1000; each next page at
|   |                                  the configured base with the cursor taken from "next"; checks the
|   |                                  page form, 16 MiB per page, page bytes held in the byte budget while
|   |                                  read, the shared deadline; stops after more than 10,000 reports
|   +-- Request builder                one build: profile (pinned and resolved through PROJ-6, or found by
|   |                                  purpose), the validFrom cut, report ids from href, sort by digest,
|   |                                  requiredExtensions, the request as JCS bytes checked with off-core's
|   |                                  readers, the discovery line, the evaluation, the discovery record
|   +-- Build outcome / discovery      the result types: a decision with request, record and discovery, or
|       record                         a refusal (BUILD_INVALID, POLICY_*, PROFILE_*, OFC_*)
+-- evaluate/Evaluation service        extended: an evaluation can carry the caller-stated evidence-set
|                                      statement (passed to off-core 0.3.0) and a deadline set by the
|                                      builder; the OVA's own RESOURCE_LIMIT decision starts with that
|                                      statement (AC-19, AC-21)
+-- resolve/Resolver                   extended: resolution with a given deadline (AC-19), and resolving
|                                      one profile by itself (AC-10) with the answers of every source
+-- fetch/Fetch location               extended: the two listing addresses under the OFC base, every
|                                      value percent-encoded (AC-11, AC-13)
+-- observe/Core metrics               extended: one count per search page (AC-34)

off-evaluator-server
+-- http/Build API                     POST /v1/evaluations:build after sign-in (role ova:evaluate):
|                                      415 / 413 (1 MiB) / 400 before the body is used, decidedAt query
|                                      parameter, the caller-connection watch and the byte budget as for
|                                      /v1/evaluations, problems with Retry-After where the spec asks,
|                                      the answer {decision, request, record + discovery}, events, metrics
+-- http/Evaluation JSON               extended: record.discovery
+-- http/Responses                     extended: a problem with a status other than the catalogue's
|                                      default (POLICY_NOT_FOUND is 404 on the policy API, 422 here) and
|                                      with a detail that lists the sources asked (PROFILE_NOT_FOUND)
+-- cli/Build-and-evaluate command     ova build-and-evaluate --input --policy [--ofc] [--definitions]
|                                      [--decided-at] [--json] [--fail-unless-fit]; exit codes 0-4
+-- metrics                            ova_discovery_searches_total{target, result}; kind "built"
+-- resources                          openapi.yaml, problem catalogue (new codes), event catalogue
                                       (discovery.searched, build.refused, kind built)

off-evaluator-e2e
+-- E2E OFC stand-in                   also answers /ofc/v1/profiles and /ofc/v1/reports with paging
+-- Build E2E tests                    FIT build by purpose, the re-run, OFC stopped, the CLI from the
                                       image, 1,000 reports within 15 s
```

## B) Data Model
Nothing is stored. Per build, only in memory:
- **the build body**: subject, profile (id + digest) or purpose, trust policy (id, digest optional), scope, evaluatedAt, id;
- **the discovery**: for the profile how it was found (`pinned` or `purpose`); for the reports the asset id, `searchedAt` (when the first report page was asked, whole seconds), number of pages, items listed, reports pinned, left out as not yet valid, pinned and withdrawn, and whether the search stopped;
- **the built request**: its JCS bytes; returned to the caller and evaluated, never kept.

Listing pages are held only while they are read and parsed; their bytes count toward the instance's byte budget (`OVA_EVALUATION_MEMORY_BYTES`) for that time.

## C) Technical Decisions
- **The builder lives in the core, the HTTP route and the CLI only translate** (AC-27 to AC-31): both entry points share the same reading of the body, the same discovery, the same request and the same refusals; the CLI differs only in where the policy comes from (a file, AC-29) and how outcomes become exit codes.
- **Listing pages go through the one Section 13 fetcher** (AC-13, AC-18): same allowlist, address checks, no redirects, timeouts; pages up to 16 MiB. The next page is always built from `OVA_OFC_BASE_URL` plus the same filters and the `cursor` value taken out of the previous page's `next`; `next` is never fetched itself. A `next` without exactly one `cursor` makes the page invalid (`503 OFC_UNAVAILABLE`).
- **A page is valid** when it is a JSON object with `items` (an array) and, optionally, `next` (a string); each report item has `digest` (`sha-256`, 64 lower-case hex), `href` (a string that becomes an absolute URL, EC-9) and `validFrom` (an RFC 3339 time), optionally `withdrawnAt`; each profile item has `id`, `version` and `digest`. Other members are ignored, so the OFC can add fields.
- **Report ids from `href`** (AC-15): an absolute `href` is used as it is; a root-relative one is appended to `OVA_OFC_BASE_URL` without its leading `/`, keeping a path prefix. A digest listed twice is pinned once (with the smallest id), and `reportResources` is sorted by digest value, so the request bytes do not depend on the listing order (AC-26).
- **The request is assembled by the OVA from off-core's readers** (AC-12, AC-20; Product Decision of 2026-12-11): the profile is read with `FitnessProfile.read`, the policy with `TrustPolicy.read`, `requiredExtensions` follows `RequestAssembler`'s rule (profile's declarations, then the policy's further ones, absent when both are empty), and the request is checked with `EvaluationRequest.read` before any report is searched, and again when complete. Its bytes are the JCS form.
- **One deadline for discovery and resolution** (AC-19): the deadline starts when the build first asks the OFC (profile or reports) and is handed to the resolver, which uses it instead of starting its own. Passed during discovery → `503 OFC_UNAVAILABLE`; passed during resolution → the `RESOURCE_LIMIT` decision of PROJ-7.
- **The discovery line goes to off-core as the evidence-set statement** (AC-21): off-core 0.3.0's `Evaluator.evaluate(…, statement)`; the OVA's own `RESOURCE_LIMIT` decision (PROJ-7 AC-30) uses the same line followed by "No revocation channel was checked.".
- **More than 10,000 reports** (AC-17): discovery stops reading pages as soon as more than 10,000 distinct reports are pinned; the request pins what was read, and the evaluation gives off-core's `RESOURCE_LIMIT` error for more than 10,000 `reportResources` (the same path as a supplied request), with the line ending "…; the search stopped after more than 10,000 reports.".
- **Order of refusals**: sign-in (AC-1) → media type, body size, JSON object (AC-2) → body members (AC-3, EC-3) → `decidedAt` / `evaluatedAt` (AC-5) → OFC configured (AC-6) → trust policy (AC-7, AC-8) → profile (AC-10, AC-11) → request form (AC-12) → report discovery (AC-13 to AC-19) → evaluation. Nothing reaches the OFC before AC-6 passes.
- **POLICY_NOT_FOUND keeps its code with status 422 here** (AC-7, AC-8): the policy API answers it with 404 (PROJ-5); the build answers 422 as the spec says. The problem writer gets an explicit status; the catalogue and `openapi.yaml` describe both uses.
- **PROFILE_NOT_FOUND lists every source asked** (AC-10, EC-6): the problem's `detail` ends with the sources and their answers, and a member `sources` gives them in the same form as the resolution record (`source`, `answer`, `cause`/`status`, `deletedAt`/`reason`). If the OFC could not be asked (no connection, timeout, an unexpected status) and no other source had the bytes, the answer is `503 OFC_UNAVAILABLE` instead.
- **PROFILE_AMBIGUOUS** (AC-11): member `versions` with `id`, `version` and `digest` of every listed profile, sorted by id, then digest value.
- **Scope** (AC-3, EC-10): the body's `scope` must be a JSON object with a string `kind`; any other kind is passed on in the request, and off-core's evaluation decides (an error decision such as `INVALID_REQUEST`), as for a supplied request. All other violations of `EvaluationRequest.read` are `422 BUILD_INVALID` (AC-12).
- **The CLI** (AC-27 to AC-32): `--ofc` is put in place of `OVA_OFC_BASE_URL` and checked with the same rules (PROJ-6 AC-1); the resolver and fetch settings are read exactly as `ova serve` reads them; no database, no gateway. The policy file is pinned by its `id` and SHA-256 and is the only authorized policy. Exit codes: 0 decision, 1 refusal (code and every issue or version on stderr), 2 usage/configuration, 3 OFC unreachable, 4 `--fail-unless-fit` and not FIT.
- **Observability** (AC-33, AC-34): the decision event and the metrics use `kind` `built`; a `discovery.searched` event with `pages`, `listed`, `pinned`, `notYetValid`, `stopped`, `durationMs`; `build.refused` with the problem code; `ova_discovery_searches_total{target="profiles"|"reports", result="ok"|"unavailable"|"invalid"}` counts every page asked; the request id goes with every search and fetch to the OFC.

## D) Dependencies
- No new packages. off-core stays at 0.3.0 (already on main), which has the evidence-set statement (off-core PROJ-19).

## E) Backend Needed?
Yes: it is a backend feature (an API route and a CLI command); it reads the existing policy store and the OFC, and stores nothing.

## F) Operations
- **New dependencies → health check:** none; the OFC is already the health component `ofc` (PROJ-3, not critical).
- **New state → `state`:** none.
- **New secrets (names only):** none.
- **Feature flag:** none (the project has no flags; the route needs the existing `OVA_OFC_BASE_URL` and answers `503 OFC_NOT_CONFIGURED` without it).
- **Changed limits:** none. `docs/operations.md` gets `OFC_PUBLIC_BASE_URL` for the combined deployment and `ova build-and-evaluate` with its settings (AC-38).

## G) Cost drivers
- **AC-27 to AC-32 (`ova build-and-evaluate` locally):** a second entry point with its own configuration from options and environment, its own exit-code mapping and an E2E test from the image · listed in the spec.
- **AC-17 (more than 10,000 reports):** a stop in the middle of discovery and a second wording of the discovery line · listed in the spec.
- **AC-37 (1,000 reports within 15 s):** one listing page of 1,000 and 1,000 fetches, 16 side by side per evaluation (PROJ-6); the E2E stand-in has to page and serve 1,000 signed reports · listed in the spec.
- **AC-19 (one deadline, pages in the byte budget):** the resolver takes a deadline from outside, and discovery takes and gives back page bytes · **not listed**, cheaper variant: separate deadlines for discovery and resolution, and pages outside the budget (bounded only by 16 MiB per page).
- **AC-36 (integration tests with an in-process stub OFC):** a stub that lists profiles and reports with paging and serves signed reports · **not listed**, cheaper variant: unit tests of the discovery with recorded pages only.

## H) Consequences
At the load from the spec (an asset with up to a few hundred reports, at most 10,000; 1,000 in the E2E check):
- **Memory:** one listing page at a time, at most 16 MiB, normally well under 1 MiB per 1,000 items; reports are fetched and verified exactly as in PROJ-7, within `OVA_EVALUATION_MAX_TOTAL_BYTES` (default 64 MiB; 1,000 reports of 2 KiB are about 2 MiB). Unchanged limits: 1 GB container, 80 MiB byte budget.
- **Response time:** one search page per 1,000 reports plus the profile search (by purpose) and the PROJ-7 evaluation; 1,000 reports of 2 KiB within 15 s (AC-37).
- **Storage growth:** none.
- **Running cost:** none beyond the OFC calls inside the combined deployment.

## Decision Log
- **The builder is a core component used by both the route and the CLI** | **Simpler alternative:** build the request inside the HTTP handler | **Why not enough:** the CLI (AC-27 to AC-31) needs the same discovery, request and refusals; duplicating them would let the two drift. (2026-12-11)
- **Discovery fetches the next page from the base URL with the cursor** | **Simpler alternative:** fetch the `next` URL the OFC returns | **Why not enough:** AC-13 forbids asking another host or path, and the stack's rule is that no fetch address is built from an answer's links. (2026-12-11)
- **The resolver accepts a deadline from the builder** | **Simpler alternative:** let the resolver start its own `OVA_RESOLVE_DEADLINE` after discovery | **Why not enough:** AC-19 asks for one deadline shared by discovery and resolution. (2026-12-11)
- **Profile resolution by itself before discovery** | **Simpler alternative:** resolve the profile with the reports during the evaluation | **Why not enough:** AC-10 needs `PROFILE_NOT_FOUND` / `503` as refusals before a request exists, and AC-20 needs the profile's `purpose.id` and `requiredExtensions` to build it. The bytes are cached by digest (PROJ-6), so the evaluation does not fetch them again. (2026-12-11)
- **The evaluation service gets the statement and deadline as parameters instead of a second service** | **Simpler alternative:** replace the first line of `limitations` after off-core decided | **Why not enough:** rejected in the spec's Product Decisions (off-core PROJ-19 states the evidence set). (2026-12-11)
- **POLICY_NOT_FOUND with status 422 through an explicit status in the problem writer** | **Simpler alternative:** a new code such as `BUILD_POLICY_NOT_FOUND` | **Why not enough:** AC-7 and AC-8 name the code `POLICY_NOT_FOUND`. (2026-12-11)
- **A scope kind other than `whole` is passed on** | **Simpler alternative:** refuse every `EvaluationRequest.read` violation as `BUILD_INVALID` | **Why not enough:** EC-10 asks that off-core decides other scopes as for a supplied request; a scope that is not an object with a string `kind` is still `BUILD_INVALID` (AC-3, AC-12). (2026-12-11)
- **Page validity checks only the members the builder uses** | **Simpler alternative:** validate pages against the OFC's full schema | **Why not enough:** a stricter check would turn a new optional OFC field into `503`; the members the builder relies on are checked strictly (EC-9). (2026-12-11)

## Implementation
- **Core (`off-evaluator-core`, package `build`):** `BuildBodyReader` (body and CLI input, AC-3, AC-4, EC-3), `BuildPolicies` (policy store or file, AC-7, AC-8), `OfcDiscovery` (paged profile and report search at the base URL with the cursor, 16 MiB per page, 10,000 reports, events `discovery.searched` and `discovery.failed`, metric hook `discoverySearch`), `RequestBuilder` (order of the checks, the request, the discovery line, `DiscoveryRecord`) and `BuildOutcome`. `Resolver.resolveProfile` resolves the profile alone with the shared deadline; `EvaluationService` takes the evidence-set statement and the deadline (`EvidenceSet`) and its `decidedAt` check is shared with the builder (`decidedAt`). `FetchLocation` builds the two search addresses.
- **Server:** `BuildApi` and `BuildJson` behind `POST /v1/evaluations:build` (in `SignedInApi`, same sign-in and role as `POST /v1/evaluations`), six new problem codes in the catalogue, `record.discovery` in `EvaluationJson`, the counter `ova_discovery_searches_total`, the events `build.refused`, `discovery.searched` and `discovery.failed` in `logging/events.json`, `openapi.yaml`; `ova build-and-evaluate` (`BuildAndEvaluateCommand`) with its exit codes in `ova --help`.
- **Tests:** integration tests with an in-process stub OFC in the core (`RequestBuilderTest`) and the server (`BuildApiTest`, `BuildAndEvaluateCommandTest`); the E2E stand-in OFC lists profiles and reports in pages, and `BuildE2eTest` covers a build by purpose with its re-run, an unreachable OFC, 1,000 reports within 15 s (AC-37) and `ova build-and-evaluate` from the image.
- **Deviations from the plan:**
  - The profile search sends only `purpose` (no `limit`): the OFC's profile listing pages by its own default and the builder reads every page anyway.
  - `BuildPolicies.store` has no branch for other digest algorithms: off-core's `Digest` accepts only `sha-256`, so a body with another algorithm is already `BUILD_INVALID`.
  - `BuildApi` refuses a `Content-Length` above 1 MiB before it opens the body stream: opening it first sends `100 Continue`, and the client then wrote the body into a closed connection (found by the server test). `POST /v1/evaluations` (PROJ-7) still opens the stream first; it is not changed here.
  - No new dependency, setting, stored state or abstraction beyond the plan.
