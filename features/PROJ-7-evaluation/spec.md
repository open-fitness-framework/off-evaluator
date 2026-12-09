# PROJ-7: Evaluation of Supplied Requests

**Status:** Planned
**Type:** Product
**Created:** 2026-12-09

## Dependencies
- PROJ-6 (resolvers): the one entry point that loads and verifies every pinned artifact from supplied files, the policy store, the cache, the OFC, mirrors and `id` locations; its resolution record; its `RESOURCE_LIMIT`
- PROJ-5 (gateway authentication and policy API): sign-in, the caller's organisation, the role `ova:evaluate`, problem details and the problem catalogue
- PROJ-4 (trust policy store): the organisation's versions that are not retired, and whether a version is retired
- PROJ-2 (CI and test environment): `deploy/compose.test.yml` and the E2E run
- off-core 0.2.0: `Evaluator`, `EvaluationPreparation` (the per-report inventory), `SupportedDefinitions`, `DefinitionPlugin`, `EvaluationLimits`

## User Stories
- As an agent or a data consumer's pipeline I want to post an evaluation request and get a fitness decision so that I can decide whether to use a data asset.
- As `off-ui` I want to post a request together with the profile and reports a person picked from their computer so that they get a decision without publishing those files first.
- As a caller I want the decision, the request it pinned and a record of what happened to every report so that I can see why a report was not used and run the same evaluation again later.
- As a caller I want to see which assertion definitions this OVA supports so that I can tell `UNSUPPORTED_DEFINITION` apart from missing evidence.
- As the operator of a combined deployment I want to choose the supported definitions to match the OFE check plug-ins we run so that the OVA understands the reports our assessors produce.
- As the operator I want an instance to stay within its memory limit under load so that a burst of large evaluations does not take it down.

## Out of Scope
- `ova evaluate` from files and the conformance adapter (PROJ-9); they reuse the built-in plug-in of this feature.
- Request building (`POST /v1/evaluations:build`, PROJ-11) and open trust (PROJ-12).
- JSON logs with request ids, and metrics (PROJ-13); this feature logs plain lines, as PROJ-6 does.
- Reproducing the specification's documented decisions end to end (PROJ-14); this feature makes it possible by configuration only.
- Definitions shipped in the image, definitions loaded from the OFC or from OFE plug-in JARs, and plug-in JARs of any kind (later features).
- Domain checks for any definition other than the §7.3 example: every other definition is supported "generic only".
- Storing decisions, requests or records; decision histories; signing decisions.
- Serving definition documents (callers get them from the OFC by digest).

## Acceptance Criteria

### Supported definitions
- [ ] AC-1: Given `OVA_DEFINITIONS_DIR` names a folder, when `ova serve` starts, then every file directly in that folder whose name ends in `.json` and does not start with `.` (symbolic links followed) is read as one `AssertionDefinition`; its reference is the document's `id` and the SHA-256 of the file's bytes. Other entries of the folder are ignored.
- [ ] AC-2: Given a file of AC-1 that cannot be read, is larger than 16 MiB, or that off-core refuses as a supported definition (e.g. not a valid `AssertionDefinition`, or a second file with the same `id` and digest), or a folder that does not exist or cannot be read, then `ova serve` exits with code `2`; the message names `OVA_DEFINITIONS_DIR`, the file name and off-core's violation code, and contains no file content.
- [ ] AC-3: Given `OVA_DEFINITIONS_DIR` is not set, or the folder holds no definition file, then `ova serve` starts with no supported definitions and logs that none are supported.
- [ ] AC-4: Given the set was read at start, then it does not change while `ova serve` runs: files added, changed or removed later have no effect until a restart.
- [ ] AC-5: Given the folder holds the specification's §7.3 example definition (`id` `https://defs.example.org/off/attribute-completeness/1.0`, SHA-256 `9e2efca934af8ac63cd33de17381b3641b0ef24031fb6eeb06e216d3099e282d`), then it is supported with the built-in plug-in. Every other definition, including one with that `id` and another digest, is supported "generic only".
- [ ] AC-6: Given the built-in plug-in and a record of that definition with `executionStatus` `completed` and a `value`, then the record is excluded with `INVALID_VALUE` when `details.presentRecords` or `details.eligibleRecords` is missing or not an integer string (`0`, or digits without a leading zero), or when `value` differs from `presentRecords / eligibleRecords` truncated downward to 12 decimal places; it is excluded with `INCONCLUSIVE` when `eligibleRecords` is `"0"`; otherwise the plug-in finds no problem. Other records of that definition are not checked by the plug-in.
- [ ] AC-7: Given `ova serve` started, then it logs one line with the number of supported definitions and how many of them use the plug-in.

### Listing supported definitions
- [ ] AC-8: Given any caller, with or without a token and with or without a configured gateway, when `GET /v1/definitions/supported` is requested, then the answer is `200` JSON `{"definitions": [...]}` with one entry per supported definition: `id`, `digest` (`algorithm` `sha-256`, `value` in lowercase hex) and `support` (`plugin` or `generic-only`), sorted by `id`, then by digest value.
- [ ] AC-9: Given no supported definitions, then the answer is `200` with `"definitions": []`.
- [ ] AC-10: Given the listing, then the answer carries `Cache-Control: public, max-age=300`.

### Calling an evaluation
- [ ] AC-11: Given `POST /v1/evaluations`, then sign-in works as in PROJ-5: no gateway configured → `503 GATEWAY_NOT_CONFIGURED`; a refused token → `401 AUTHENTICATION_FAILED`; gateway keys unavailable → `503 GATEWAY_JWKS_UNAVAILABLE`; a valid token without the role `ova:evaluate` → `403 ROLE_MISSING` (`ova:policy-admin` alone is not enough). In none of these cases is the body evaluated.
- [ ] AC-12: Given `Content-Type: application/json` (parameters such as `charset` allowed), then the body bytes, exactly as received and whatever they hold (also an empty body or bytes that are not JSON), are the evaluation request, and no files are supplied.
- [ ] AC-13: Given `Content-Type: multipart/form-data`, then the part named `request` is the evaluation request and every part named `file` is a supplied file. The bytes of each part are used exactly as received; file names, part content types and part order have no effect.
- [ ] AC-14: Given a multipart body without a `request` part, with more than one `request` part, with a part of another name, or one that cannot be parsed, then the answer is `400 INVALID_BODY`.
- [ ] AC-15: Given any other content type, or none, then the answer is `415 UNSUPPORTED_MEDIA_TYPE`.
- [ ] AC-16: Given the request reads as a valid evaluation request, then every artifact it pins is resolved through PROJ-6 for the caller's organisation, with every source PROJ-6 allows; a supplied trust policy is never used (PROJ-6).
- [ ] AC-17: Given the request bytes do not read as a valid evaluation request without declared extensions (off-core's step 1: over the document limit, invalid, or with `requiredExtensions`), then nothing is resolved and no source is asked, and the decision is the one off-core gives for these bytes (`RESOURCE_LIMIT`, `INVALID_REQUEST` or `UNSUPPORTED_EXTENSION`).

### Trust policy
- [ ] AC-18: Given an evaluation, then the trust policies off-core authorizes are exactly the caller organisation's versions that are not retired (PROJ-4), and the pinned policy's bytes come only from the policy store (PROJ-6).
- [ ] AC-19: Given the pinned trust policy is not one of them (another organisation's policy, a retired version, an unknown policy, or an organisation with no versions at all), then the decision is an evaluation error with `POLICY_UNAVAILABLE` and any other input error off-core finds, exactly as off-core decides for a policy that is not authorized.
- [ ] AC-20: Given the policy store cannot be reached while an evaluation needs it, then the answer is `503 STORE_UNAVAILABLE` and there is no decision; it is never a decision with `POLICY_UNAVAILABLE`.

### Decision identity and time
- [ ] AC-21: Given an evaluation, then the decision's `id` is a fresh `urn:uuid:` (UUID version 4, lowercase) per call; two calls with the same body get different ids.
- [ ] AC-22: Given a decision, then `evaluator.id` is the value of `OVA_EVALUATOR_ID` (default `https://open-fitness-framework.org/ova`) and `evaluator.version` is the OVA's version from the image (`APP_VERSION`). A value of `OVA_EVALUATOR_ID` that is not an absolute URI stops `ova serve` with exit code `2`.
- [ ] AC-23: Given no `decidedAt` query parameter, then `decidedAt` is the current time truncated to whole seconds. When the request's `evaluatedAt` is later than that by at most 60 seconds, then `decidedAt` is the request's `evaluatedAt`. Here and in AC-24 and AC-25, the request's `evaluatedAt` is taken whenever the request bytes are a JSON object whose `evaluatedAt` is a valid timestamp (§4.2), also when the request is otherwise invalid.
- [ ] AC-24: Given no `decidedAt` query parameter and a request whose `evaluatedAt` is more than 60 seconds after the current time, then the answer is `422 EVALUATED_AT_IN_FUTURE` and there is no decision; the problem's `detail` says to set `decidedAt` or correct `evaluatedAt`.
- [ ] AC-25: Given a `decidedAt` query parameter that is a timestamp as in §4.2 (`YYYY-MM-DDTHH:MM:SSZ`, e.g. `2026-11-28T12:00:00Z`), then the decision's `decidedAt` is exactly that value, also when it lies in the past or in the future. Any other value → `400 INVALID_DECIDED_AT`; a value earlier than the request's `evaluatedAt` → `422 DECIDED_AT_BEFORE_EVALUATED_AT`.

### Response
- [ ] AC-26: Given an evaluation that produced a decision (also an evaluation error), then the answer is `200` `application/json` with `Cache-Control: no-store` and exactly the members `decision`, `request` and `record`.
- [ ] AC-27: Given the answer, then `decision` is the `FitnessDecision` as off-core returned it, except the `RESOURCE_LIMIT` decision of AC-30, which the OVA writes in the same form. Its `request` member has as digest the SHA-256 of the request bytes received, and as `id` the request's `id` when the bytes are a JSON object whose `id` is an absolute URI, otherwise `urn:ova:unreadable-request`.
- [ ] AC-28: Given the answer, then `request` is the received request as a JSON value when the bytes are JSON, otherwise `null`.
- [ ] AC-29: Given the same request bytes, supplied files, policy store contents and supported definitions, when the evaluation runs twice, then the two decisions are equal except `id` and `decidedAt`, and the two records are equal except `resolution`; neither depends on the order of the supplied files.
- [ ] AC-30: Given the resolution ends with `RESOURCE_LIMIT` (more than `OVA_EVALUATION_MAX_TOTAL_BYTES` in all, AC-47, or the deadline passed), then the decision is an evaluation error: `evaluationStatus` `error`, `result` `null`, `requirementResults` empty, `errors` with exactly one entry with code `RESOURCE_LIMIT`, and `limitations` the two fixed lines off-core writes ("Submitted-only evidence set; no discovery was performed." and "No revocation channel was checked."). In the record, every entry of `record.reports` is `not-checked`, `record.trustPolicy` is as in AC-33, `record.definitions` is empty, and `record.resolution` is `null`, because PROJ-6 hands on no record when a limit ends the resolution.

### Evaluation record
- [ ] AC-31: Given a completed decision, then `record.reports` has one entry per `reportResources` entry, in request order, each with `id`, `digest` and exactly one `status`:
  - `excluded` with `reasons`, when off-core excluded or quarantined the report before matching (its reasons in off-core's order, e.g. `REPORT_UNAVAILABLE`, `DIGEST_MISMATCH`, `UNTRUSTED_ISSUER`, `REPORT_ID_EQUIVOCATION`), or when it was applicable and every trace entry that names it is in an `excludedTrace` (then `reasons` are the distinct codes of those entries, sorted);
  - `accepted`, when at least one `acceptedTrace` entry names it;
  - `irrelevant`, when it was applicable and no trace entry names it;
  - `duplicate` with `duplicateOf` (`id` and `digest` of the entry that carries the state), when off-core counted it as a duplicate.
- [ ] AC-32: Given a decision that is an evaluation error, then every entry of `record.reports` has status `not-checked`; given request bytes that do not read as a valid request (AC-17), then `record.reports` is empty.
- [ ] AC-33: Given a request that reads as a valid request, then `record.trustPolicy` has the pinned policy's `id`, `digest` and `state`: `authorized`, `retired` (a version of the caller's organisation that is retired), or `not-in-store` (no version of the caller's organisation has that `id` and digest, which includes another organisation's policy). For other request bytes `record.trustPolicy` is `null`.
- [ ] AC-34: Given the profile was resolved and valid, then `record.definitions` lists each distinct definition (`id` and `digest`) its requirements use, sorted by `id`, then by digest value, with `support` `plugin`, `generic-only` or `unsupported`; otherwise `record.definitions` is empty.
- [ ] AC-35: Given a resolution that completed, then `record.resolution` is PROJ-6's resolution record as JSON:
  - `artifacts`: one entry per pinned artifact in PROJ-6's order (profile, trust policy, then reports in request order), each with `role` (`profile`, `trustPolicy`, `report`), `id`, `digest`, `asked` and `outcome`; `outcome` is `resolved` with `source` and `fromCache` (boolean), or `missing`;
  - `asked`: the sources that were asked and did not provide the artifact, in order, each with `source` and `answer` (`not-found`, `deleted`, `other-bytes`, `too-large` or `unavailable`); `deleted` has `deletedAt` and `reason` when the OFC gave them in a well-formed shape; `unavailable` has `cause` (`timeout`, `connection`, `refused` or `status`), and with `status` also `status`, the HTTP status as an integer;
  - `unusedFiles`: the supplied files no pinned artifact used, each with `digest` and `size` in bytes, sorted by digest value.
  When nothing was resolved (AC-17), `artifacts` is empty and every supplied file is listed in `unusedFiles`.
- [ ] AC-36: Given a record, then it contains no base URL, query string, token, file name, artifact bytes or policy content; source names are those of PROJ-6 (`supplied`, `policy-store`, `ofc`, `mirror-1`, …, `id-location`).

### Limits and capacity
- [ ] AC-37: Given a body larger than `OVA_EVALUATION_MAX_BODY_BYTES` (default `67108864`, 64 MiB), then reading stops at the limit and the answer is `413 REQUEST_TOO_LARGE`; given more than 10,001 `file` parts, then the answer is `413 REQUEST_TOO_LARGE` as well.
- [ ] AC-38: Given request bytes larger than 16 MiB within the body limit, then the decision is off-core's `RESOURCE_LIMIT` evaluation error and nothing is resolved (AC-17); given a `file` part larger than 16 MiB, then it is listed in `unusedFiles` (PROJ-6).
- [ ] AC-39: Given the running evaluations of one instance, then the bytes they hold in all never exceed `OVA_EVALUATION_MEMORY_BYTES` (default `83886080`, 80 MiB: one evaluation of the largest size, `OVA_EVALUATION_MAX_TOTAL_BYTES` of artifacts plus a 16 MiB request). Counted are request bodies as they are read, the bytes each fetch has received so far, and resolved artifacts until the answer is sent; each byte counts once, and supplied files no pinned artifact uses are released when resolution has matched them. The PROJ-6 cache is not counted.
- [ ] AC-40: Given an evaluation needs room in the budget and none is free, then it waits, in order of arrival, up to 10 seconds; then it ends with `503 EVALUATION_CAPACITY` and `Retry-After: 5`, without a decision, its open fetches are cancelled and its bytes released.
- [ ] AC-41: Given `OVA_EVALUATION_MAX_BODY_BYTES`, `OVA_EVALUATION_MEMORY_BYTES` or `OVA_EVALUATION_MAX_TOTAL_BYTES` is not a whole number greater than zero, `OVA_EVALUATION_MAX_TOTAL_BYTES` is below `16777216` or above `268435456`, `OVA_EVALUATION_MEMORY_BYTES` is below `OVA_EVALUATION_MAX_TOTAL_BYTES` plus `16777216`, or `OVA_EVALUATION_MAX_BODY_BYTES` is above `OVA_EVALUATION_MEMORY_BYTES`, then `ova serve` exits with code `2` and names the setting.
- [ ] AC-42: Given the image in the E2E environment (`mem_limit: 1g`, default settings) and, sent at the same time, 8 evaluations each pinning about 60 MiB of reports from an issuer the policy trusts, plus one pinning about 100 MiB (reports of up to 16 MiB made of many records of ordinary size, served by the E2E run's stub OFC at `e2e-ofc.test`, PROJ-3), then each of the 8 answers `200` with a decision or `503 EVALUATION_CAPACITY`, the one over the limit answers `200` with the `RESOURCE_LIMIT` decision, the container is not killed and logs no `OutOfMemoryError`, and `/livez` answers `200` throughout.
- [ ] AC-47: Given `OVA_EVALUATION_MAX_TOTAL_BYTES` (default `67108864`, 64 MiB; at most `268435456`, off-core's own limit), then it is the total of resolved bytes per evaluation for both PROJ-6's resolution (in place of its fixed 256 MiB) and off-core's evaluation (`EvaluationLimits.withMaxTotalResolvedBytes`): an evaluation whose pinned artifacts exceed it ends with a `RESOURCE_LIMIT` decision (AC-30, or off-core's), never with a wait for room in the budget and never with `503 EVALUATION_CAPACITY` when it is alone on the instance.

### Logging, API description and tests
- [ ] AC-43: Given an evaluation, then the OVA logs one line when it ends: `evaluationStatus`, `result`, the error codes, the number of reports, the resolved bytes and the duration in milliseconds; a refused call logs its problem code. No line holds a token, the organisation, request or artifact content, report or profile ids, or a query string.
- [ ] AC-44: Given `openapi.yaml`, then it describes `GET /v1/definitions/supported` (public) and `POST /v1/evaluations` (both content types, the `decidedAt` query parameter, the `200` body with `decision`, `request` and `record`, and every problem of this feature); the OpenAPI description says that the OVA stores no decision or request and that keeping them is the caller's task. The new problem codes are in the problem catalogue.
- [ ] AC-45: Given the E2E tests in CI, then with a definitions folder mounted in `deploy/compose.test.yml` (test definitions committed as plain JSON, including the §7.3 example definition) and keys generated at test time, they publish a trust policy through the API and cover: a FIT decision from a multipart call with a supplied profile and report; an `application/json` call whose profile the stub OFC serves and whose report no source holds (NOT_ASSESSABLE, the report `excluded` with `REPORT_UNAVAILABLE`); an untrusted issuer (`UNTRUSTED_ISSUER`); the plug-in's `INVALID_VALUE`; `POLICY_UNAVAILABLE` for a retired version with `record.trustPolicy.state` `retired`; the listing; and AC-42. Every response is validated against `openapi.yaml`.
- [ ] AC-46: Given a request with 1,000 supplied reports of about 2 KiB each from a trusted issuer, when it is posted as multipart in the E2E environment, then the decision is answered within 10 seconds.

## Edge Cases
- EC-1: The caller's organisation has no trust policy versions at all → the decision has `POLICY_UNAVAILABLE` (AC-19) and `record.trustPolicy.state` `not-in-store`.
- EC-2: The request pins a policy id and digest of another organisation → the same as an unknown policy: `POLICY_UNAVAILABLE` and `not-in-store`; nothing tells the caller that the policy exists elsewhere.
- EC-3: The same report is pinned twice in `reportResources` → it is resolved once (PROJ-6); the second entry is `duplicate` with `duplicateOf` naming the first.
- EC-4: Two applicable reports from different issuers have the same payload `id`, so trace entries name both → each entry takes the status derived from the trace entries with that `id`.
- EC-5: A file is supplied twice → when a pinned artifact uses it, it is used once and neither copy is listed as unused; otherwise each copy is listed in `unusedFiles` (PROJ-6). A file equal to the request bytes is listed as unused unless the request pins it.
- EC-6: The caller closes the connection during an evaluation → its fetches are cancelled and its bytes released; nothing is logged as an error.
- EC-7: A `decidedAt` query parameter is given more than once → `400 INVALID_DECIDED_AT`.
- EC-8: A profile requirement uses a definition that is not in the folder → that requirement is `UNKNOWN` with `UNSUPPORTED_DEFINITION` (off-core), and `record.definitions` lists the definition as `unsupported`.
- EC-9: Two instances of one deployment have different definition folders → the same request can get different decisions; the operations document requires one folder for all instances (not checked by the OVA).
- EC-10: A body arrives with `Transfer-Encoding: chunked` and no length → the body limit and the budget apply to the bytes as they arrive.

## Technical Requirements (optional)
- New settings, all checked at `ova serve` start (exit code `2`, naming the setting): `OVA_DEFINITIONS_DIR`, `OVA_EVALUATOR_ID`, `OVA_EVALUATION_MAX_BODY_BYTES`, `OVA_EVALUATION_MEMORY_BYTES`, `OVA_EVALUATION_MAX_TOTAL_BYTES`; listed in `docs/operations.md`, section 6, with a note that the combined deployment mounts the same definitions folder on every instance and keeps it in step with the OFE's check plug-ins, and that a change takes a restart.
- New problem codes: `INVALID_BODY` (400), `INVALID_DECIDED_AT` (400), `REQUEST_TOO_LARGE` (413), `EVALUATED_AT_IN_FUTURE` (422), `DECIDED_AT_BEFORE_EVALUATED_AT` (422), `EVALUATION_CAPACITY` (503).
- Clock and UUID generator are injected; tests use `Clock.fixed`.
- Evaluation stays in `off-evaluator-core` (`definition` and `evaluate` packages); multipart parsing, problem details and the response JSON live in `off-evaluator-server`.
- Test definitions and test reports are plain JSON or generated at test time; no private key or JWS is committed.

## Open Questions
- [ ] _none_

## Product Decisions
- Supported definitions are a per-deployment choice: the image ships none, and `OVA_DEFINITIONS_DIR` names a folder of definition documents, read once at start. A deployment supports exactly the definitions its OFE check plug-ins implement (and any it adds for other assessors); third-party definitions need no code in the OVA, only their documents. Replaces the PRD's fixed list (2026-12-09).
- The specification's example definitions are not real definitions: they overlap in name, not in identity, with the OFE's (`defs.example.org/off/…` against `open-fitness-framework.org/defs/…`), and its INSPIRE example is not `off-checks-inspire-tn`. They are configured only where the documented decisions are reproduced (PROJ-14, the example environment) (2026-12-09).
- One built-in plug-in, for the §7.3 example definition at its exact digest, used whenever that definition is in the folder; the conformance adapter (PROJ-9) needs it too. All other definitions are "generic only"; plug-in JARs stay a later feature (2026-12-09).
- A missing definition fails safe: the requirement is `UNKNOWN` with `UNSUPPORTED_DEFINITION`, never a wrong FIT; the listing and `record.definitions` make the difference visible (2026-12-09).
- Two body forms: the raw request as `application/json`, or `multipart/form-data` with one `request` part and `file` parts. Exact bytes are kept for digests; no JSON envelope and no base64 (2026-12-09).
- The answer is `{decision, request, record}`; the decision pins the request by the digest of the bytes received. For a supplied request the caller keeps the exact file; `request` is for reading (2026-12-09).
- The evaluation record accounts for every report as `accepted`, `excluded`, `duplicate` or `irrelevant` (§11), and `not-checked` when the evaluation ended before reports were checked; it says whether the pinned policy is authorized, retired or not in the store (settles PROJ-4's open question), which definitions the profile uses and how they are supported, and PROJ-6's resolution record (2026-12-09).
- `unavailable` in the resolution record is split into `cause` and `status`, so programs need not parse `status 503` (2026-12-09).
- Body limit 64 MiB by default: most bytes come from the OFC by digest; larger local sets belong to the CLI (PROJ-9) (2026-12-09).
- A per-instance byte budget, by default exactly one evaluation of the largest size (80 MiB), counts bytes as they arrive, including fetch buffers; running out is the instance's limit, so the call waits up to 10 s and then gets `503 EVALUATION_CAPACITY`, not a decision with `RESOURCE_LIMIT` (2026-12-09).
- The total per evaluation is 64 MiB by default, not off-core's 256 MiB: off-core 0.2.0 holds each verified report as a model plus a JSON copy, more than 5 times its bytes, so one evaluation of 208 MiB of trusted reports ran out of a 600 MB heap (factory question on #24). The same total applies to PROJ-6's resolution, so a larger evaluation always gets a `RESOURCE_LIMIT` decision instead of waiting for room it can never get. `OVA_EVALUATION_MAX_TOTAL_BYTES` lets a deployment with more memory raise it up to 256 MiB together with the budget; a lighter report model in off-core would allow a higher default (2026-12-09, replaces the 272 MiB budget).
- `GET /v1/definitions/supported` is public, sorted, cached for 5 minutes, and serves no documents (2026-12-09).
- `evaluator.id` is set per deployment (`OVA_EVALUATOR_ID`), so a decision names the deployment whose configuration decided; `evaluator.version` is always the OVA's own version (2026-12-09).
- `decidedAt` from the clock (whole seconds) unless the caller sets it; within 60 s of clock skew it becomes `evaluatedAt`, beyond that `422`; decision `id` a fresh `urn:uuid:` (2026-12-09, as decided in `/init`).
