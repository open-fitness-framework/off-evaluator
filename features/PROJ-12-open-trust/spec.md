# PROJ-12: Open trust

**Status:** Planned
**Type:** Product
**Created:** 2026-12-11

## Dependencies
- PROJ-11 (request building): the build call, discovery, the pinned reports and their listed issuers, the evidence-set statement, the record with `discovery`, `ova build-and-evaluate` and its exit codes; this feature adds `trust: "open"` as the alternative to `trustPolicy`
- PROJ-8 (policy drafts): the rules for fetching an issuer's JWKS and for usable keys (PROJ-8 AC-11, AC-12, AC-21), the key notes and failure codes (AC-17, AC-19)
- PROJ-4 (trust policy store): adding a version as `generated` with a change record (PROJ-4 AC-8), identical bytes, concurrent additions (AC-9), retiring, pseudonymising
- PROJ-5 (gateway authentication and policy API): the role `ova:evaluate`, the policy lists (generated versions appear there), the one fetcher with the Section 13 controls
- PROJ-6 (resolvers) and PROJ-7 (evaluation): the authorized policies, the evaluation record (`record.trustPolicy`)
- PROJ-13 (observability): the policy-change event with `sub`, the event catalogue, the metrics
- PROJ-2 (CI and test environment): the E2E run, the stub OFC and PROJ-8's TLS stub for issuer JWKS

## User Stories
- As an agent or a data consumer who has not decided whom to trust yet I want to ask for a decision under open trust, so that I get an answer on the evidence the catalogue holds instead of none.
- As that caller I want the decision to say plainly that no curated policy was applied and which issuers were trusted, so that nobody mistakes an open-trust FIT for a FIT under a reviewed policy.
- As a caller I want the generated policy pinned and kept in my organisation's store, so that I can re-run exactly the same evaluation later.
- As a policy owner I want generated policies to be ordinary versions of my organisation, listed as `generated` with who caused them and retirable like any version, so that open trust stays visible and a retired key set stays blocked.
- As a CI pipeline without a running OVA I want open trust in `ova build-and-evaluate` with the generated policy written to a file, so that the run can be repeated with `ova evaluate`.

## Out of Scope
- Open trust for supplied requests (`POST /v1/evaluations`); open trust is a choice of request building only.
- Trusting every issuer of the OFC issuer directory; only the issuers of the pinned reports are considered.
- A cache of issuer JWKS; keys are fetched on every open-trust build, as for drafts.
- A per-organisation default policy or a setting that turns open trust off for an organisation.
- Policy-wide members in generated policies (`allowedMethods`, `maxAssessmentAgeSeconds`, `allowedCoverage`, `evidenceAccess`): §8.2's defaults apply.
- A second `limitations` entry for open trust, or an off-core change for several statements; the evidence-set statement carries it.
- Keys from anywhere but the issuer URI: never the directory's `jwksUrl`, never a key from a report.
- The `off-design` alignment (open trust as the opt-out): a follow-up in that repository, listed in the PRD.

## Acceptance Criteria

### Calling an open-trust build
- [ ] AC-1: Given `POST /v1/evaluations:build`, then the body has exactly one of `trustPolicy` (PROJ-11) and `trust` with the value `"open"`; both, neither, or another value of `trust` → `422 BUILD_INVALID`. Everything else about the call is PROJ-11's, with the role `ova:evaluate`.

### Issuers and keys
- [ ] AC-2: Given an open-trust build, then after discovery (PROJ-11 AC-13 to AC-17) the issuers considered are exactly the distinct `issuer` values the OFC listed for the pinned reports.
- [ ] AC-3: Given an issuer whose URI is an absolute `https` URI, then its JWKS is fetched at the issuer URI without its fragment through PROJ-5's fetcher with PROJ-8 AC-21's controls (at most 256 KiB and 5 s, no redirects); the same URL is fetched at most once per build, at most 8 fetches run at the same time, and nothing is cached. An issuer whose URI is not `https` is left out with `ISSUER_NOT_HTTPS` and nothing is fetched for it.
- [ ] AC-4: Given a fetched JWKS, then its usable keys are those of PROJ-8 AC-11, each becomes a policy key as in PROJ-8 AC-12 (all usable keys, in JWKS order), and every key left out gets a note as in PROJ-8 AC-17 (`KEY_NOT_P256`, `KEY_WITHOUT_KID`, `KEY_KID_NOT_HTTPS`, `KEY_ALG_NOT_ES256`, `KEY_USE_NOT_SIG`).
- [ ] AC-5: Given an issuer whose keys cannot be used, then it is left out of the policy with one code, and the build goes on: `JWKS_UNAVAILABLE` (with `cause` as in PROJ-8 AC-19), `JWKS_TOO_LARGE`, `JWKS_INVALID`, `JWKS_PRIVATE_KEY` or `NO_USABLE_KEY`.
- [ ] AC-6: Given a key id that the usable keys of two or more issuers share, or that occurs twice in one JWKS, then that key is left out for every issuer concerned with the note `DUPLICATE_KID`; an issuer left with no key is left out with `NO_USABLE_KEY`.
- [ ] AC-7: Given key fetching, then it ends at the latest 30 s after it began, and when `OVA_RESOLVE_DEADLINE` (shared with discovery and resolution, PROJ-11 AC-19) passes first, at that moment; every fetch still open then counts as `JWKS_UNAVAILABLE` with `cause` `timeout`.
- [ ] AC-8: Given no issuer is left (also when no report was pinned), then the answer is `422 OPEN_TRUST_NO_ISSUER` with `issuers`: every issuer considered with its code; nothing is stored and there is no decision.

### The generated policy
- [ ] AC-9: Given the issuers left, then the generated policy is a `TrustPolicy` with `specVersion` `0.3-draft`, `type` `TrustPolicy`, `id` `urn:ova:open-trust`, `version` (AC-10) and `trustedIssuers` sorted by issuer URI (byte order), each with its keys (AC-4, AC-6) and as `allowedDefinitions` the distinct definitions the profile's requirements use, sorted by `id`, then by digest value; it has no other member, and off-core accepts it as a `TrustPolicy`.
- [ ] AC-10: Given a generated policy, then its `version` is the lowercase hexadecimal SHA-256 of the JCS form of the policy without `version`, and its stored bytes are the JCS form of the whole policy; the same issuers, keys and definitions always give byte-identical policies.
- [ ] AC-11: Given a generated policy, then it is added to the caller's organisation as `generated`, with a change record of action `generated` and the caller's `sub` (PROJ-4 AC-8). Given the organisation already holds these exact bytes and they are not retired, then that version is used: no new version and no new change record; concurrent builds that generate the same bytes leave exactly one version and one change record (PROJ-4 AC-9).
- [ ] AC-12: Given the organisation holds these exact bytes and they are retired, then the answer is `422 OPEN_TRUST_RETIRED` naming the digest, and there is no decision. Given the store cannot be reached, then the answer is `503 STORE_UNAVAILABLE` with `Retry-After`.
- [ ] AC-13: Given a build that reaches evaluation, then the request pins the generated policy (`urn:ova:open-trust` and its digest) and the authorized policies are the organisation's versions that are not retired, as in PROJ-11 AC-9; the generated version is listed, read, diffed and retired through the API like any version (PROJ-5), with kind `generated`.

### Decision and record
- [ ] AC-14: Given an open-trust build, then the evidence-set statement passed to off-core is PROJ-11's discovery line (AC-21, including its stopped variant) followed by " Open trust: no curated trust policy was applied; every issuer of these reports with a usable EC P-256 key was trusted for the profile's definitions."; it stays one line.
- [ ] AC-15: Given any evaluation (supplied or built) whose pinned policy is a version of the caller's organisation, then `record.trustPolicy` also has `kind` (`published` or `generated`); for `not-in-store` it has no `kind`.
- [ ] AC-16: Given an open-trust build, then the record has `openTrust` with `policy` (`stored` or `reused`), `issuers` (every issuer considered, sorted by URI, each with `issuer` and `trusted`; a trusted one with `keys`, the number of keys taken; a left-out one with `code`, and `cause` where AC-5 gives one) and `notes` (the key notes of AC-4 and AC-6, each with `issuer`, `code` and `kid` or `position`).
- [ ] AC-17: Given the returned request serialized with JCS, when the same organisation posts it to `POST /v1/evaluations` with the same OFC content and supported definitions, then the decision equals the built one except `id`, `decidedAt` and the first line of `limitations`.
- [ ] AC-18: Given two open-trust builds with the same body (including `id` and `evaluatedAt`), OFC content, JWKS answers, store and supported definitions, then the generated policies and the requests have the same bytes, and the decisions are equal except `id`, `decidedAt` and `<searchedAt>` in the statement.

### `ova build-and-evaluate`
- [ ] AC-19: Given `ova build-and-evaluate --open-trust --policy-out <file>`, then `--open-trust` takes the place of `--policy` (exactly one of them, otherwise exit `2`), and `--policy-out` is required with `--open-trust` and not allowed without it (exit `2`); a path that cannot be written → exit `2` before anything is fetched.
- [ ] AC-20: Given the command with `--open-trust`, then the policy is generated as in AC-2 to AC-10 and is the only authorized policy; nothing is stored; the file receives the exact bytes of the pinned policy (an existing file is replaced) before the evaluation runs; the statement and `record.openTrust` (with `policy` `generated`) are as in the API; `OPEN_TRUST_NO_ISSUER` exits `1` with every issuer and its code on stderr. Given the saved request and the file, `ova evaluate --request <request> --policy <file>` gives the same decision except `id`, `decidedAt` and the first line of `limitations`.

### Observability
- [ ] AC-21: Given an open-trust build, then an event has the number of issuers considered, trusted and left out, the number of keys taken, `policy` (`stored`, `reused` or `refused`) and `durationMs`, and no issuer URI, key or `kid`; when a version is stored, the policy-change event of PROJ-13 AC-6 is logged with action `generated` and the caller's `sub`. The events and problem codes are in their catalogues.
- [ ] AC-22: Given metrics are on, then the evaluation metrics have the label `trust` (`curated`, `open`), `ova_open_trust_policies_total` (`result`: `stored`, `reused`, `refused`) counts generated policies, and `ova_open_trust_issuers_total` (`outcome`: `trusted`, `left_out`) counts issuers.

### API description, documentation, tests and limits
- [ ] AC-23: Given `openapi.yaml`, then it describes `trust`, `record.openTrust`, `kind` in `record.trustPolicy` and the problems `OPEN_TRUST_NO_ISSUER` and `OPEN_TRUST_RETIRED`.
- [ ] AC-24: Given `docs/operations.md`, then it says that generated versions build up in each organisation's store (one per distinct content, `urn:ova:open-trust`), that retiring one blocks exactly that content for open trust, and that the policy lists show them with kind `generated`; the CLI settings list `--open-trust` and `--policy-out`.
- [ ] AC-25: Given the integration tests with an in-process stub OFC and stub JWKS, then they cover each code of AC-3 and AC-5, `DUPLICATE_KID` across issuers and within one JWKS, `OPEN_TRUST_NO_ISSUER`, a reused version, `OPEN_TRUST_RETIRED`, the version of AC-10 for a known policy, and concurrent builds generating the same bytes. Server integration tests with issuer JWKS served over TLS by a stub cover the service path through `POST /v1/evaluations:build`: an open-trust build that is FIT, with the statement of AC-14 and the generated version listed with kind `generated`; the same build again, which reuses the version; and the re-run of AC-17.
- [ ] AC-26: Given the E2E tests in CI, with issuer keys, a test CA and a TLS certificate for the issuer host generated at test time, and the issuer JWKS served over `https` by the E2E run, then `ova build-and-evaluate --open-trust --policy-out` from the image, given the test CA through `OVA_FETCH_CA_FILE`, gives a FIT decision with the statement of AC-14, and `ova evaluate` from the image with the saved request and policy gives the same decision except `id`, `decidedAt` and the first line of `limitations`. No private key or certificate is committed.
- [ ] AC-27: Given the E2E environment and `ova build-and-evaluate --open-trust` from the image that finds 1,000 reports of about 2 KiB each from 10 issuers at the stub OFC, with their JWKS served over `https` as in AC-26, then the command exits within 20 s (measured from the start of the command to its exit).

## Edge Cases
- EC-1: An issuer whose JWKS holds only RSA keys → left out with `NO_USABLE_KEY` and notes `KEY_NOT_P256`; its reports are excluded with `UNTRUSTED_ISSUER`.
- EC-2: The asset has no reports → no issuer → `422 OPEN_TRUST_NO_ISSUER` with an empty `issuers`; a build with a curated policy would give a decision instead.
- EC-3: Two issuer URIs that differ only in their fragment → one fetch; their keys share every key id, so both are left out (`DUPLICATE_KID`, then `NO_USABLE_KEY`).
- EC-4: An issuer publishes a new key after an administrator retired the generated version → the content differs, a new version is stored, and the build goes on.
- EC-5: The OFC lists an issuer that differs from the credential's `issuer` inside the report → the policy trusts the listed issuer, and off-core excludes the report with `UNTRUSTED_ISSUER`.
- EC-6: More than 10,000 reports → discovery stops (PROJ-11 AC-17); the policy is generated from the issuers of the reports read, and the decision is `RESOURCE_LIMIT` with the stopped statement and the open-trust sentence.
- EC-7: A caller names `trustPolicy` `{"id": "urn:ova:open-trust"}` in a curated build → the newest generated version that is not retired is pinned (PROJ-11 AC-7); it is the organisation's own version, and nothing is generated.
- EC-8: An issuer answers with a redirect → `JWKS_UNAVAILABLE` with `cause` `status`, as in PROJ-8.
- EC-9: The same issuer appears in thousands of reports → fetched once.

## Load and limits
- **Expected load:** an asset's reports come from a handful of issuers; one JWKS fetch per distinct issuer and build, at most 8 at a time. The store gains one generated version per distinct content and organisation; repeated builds on the same asset with unchanged keys add nothing.
- **Limits:** key fetching at most 30 s and within `OVA_RESOLVE_DEADLINE` (AC-7); 1,000 reports from 10 issuers within 20 s (AC-27).

## Technical Constraints
- None.

## Open Questions
- [ ] _none_

## Product Decisions
- **Only the issuers of the pinned reports are trusted** (2026-12-11): a report can only be accepted if its issuer is in the policy, and every report's issuer is in the directory, so the decision is the same as with every directory issuer; it costs one fetch per issuer of the asset and gives a policy a reviewer can read.
  - Rejected: every issuer of the OFC directory (as the PRD worded it), because every open-trust build would fetch the JWKS of the whole directory, which reaches the 30 s limit with a few hundred issuers or needs a cache, and the pinned policy would trust many issuers unrelated to the asset.
- **Open trust is stated in the one evidence-set statement** (2026-12-11): the open-trust sentence follows the discovery line in the same entry, which off-core 0.3.0 allows, so no off-core change is needed.
  - Rejected: an off-core change for several statements, because PROJ-12 would wait for another off-core release and another move.
  - Rejected: the OVA adding a second line itself, because the OVA would edit decisions off-core produced (as rejected in PROJ-11).
- **Call shape and the generated policy** (2026-12-11): `trust: "open"` in place of `trustPolicy`, for builds only and with `ova:evaluate`, as the PRD says; one id `urn:ova:open-trust` per organisation and a `version` computed from the content, so identical content is one version and repeated builds do not grow the store; no policy-wide members; a retired identical version refuses the build, so open trust never sidesteps a retirement; `record.trustPolicy` shows `kind`, so a re-run shows `generated` too.
- **Unusable issuers are left out, not fatal** (2026-12-11): open trust runs without an administrator, so one unreachable issuer must not block every open-trust build for an asset; its reports are excluded with `UNTRUSTED_ISSUER`, and `record.openTrust` says why. A shared key id is left out for every issuer concerned, because off-core allows each key id once per policy.
  - Rejected: PROJ-8's all-or-nothing failure, because it suits a reviewed draft, not an unattended build.
- **No issuer left is a refusal** (2026-12-11): §8.2 needs at least one trusted issuer, so there is no valid policy to pin.
- **The CLI supports open trust with `--policy-out`** (2026-12-11): the CLI has no store, so the generated policy is written to a file the user names, and `ova evaluate` re-runs the decision with it.
  - Rejected: open trust only in the API, because a CI pipeline without curated policies would need a running OVA.
- **The service path is tested in integration tests, the CLI round trip and the limit in E2E** (2026-12-11, pre-check of the handover): open trust fetches keys only at the `https` issuer URI, so E2E needs a test CA generated at test time; the CLI takes it through `OVA_FETCH_CA_FILE` per run, while the `ova` service reads that setting at start, before the tests generate the CA. Server integration tests with a TLS stub cover the service's FIT build, reuse and re-run.
  - Rejected: the service path in E2E (AC-26 as first written, "as in PROJ-8's E2E tests", which serve JWKS over `http`), because the service would have to be restarted with an extra mount during the E2E run, and fails to start if the CA file is missing at the first `compose up`; given up is image-level proof that the running service fetches keys over TLS.
- **Observability, tests and limits** (2026-12-11): events and metrics count issuers and policies without issuer URIs; storing a generated version is a policy change and logs the `sub`; integration tests for every leave-out case, E2E for one FIT build, reuse, re-run and the CLI; 20 s for 1,000 reports from 10 issuers.

## Accepted cost drivers
- AC-19 and AC-20 "open trust in `ova build-and-evaluate` with `--policy-out`" (notable): generation without a store, the file written before the evaluation, a round trip through `ova evaluate`; kept, because a CI pipeline without curated policies gets open trust without a running OVA (2026-12-11).
- AC-26 "the CLI round trip in E2E over TLS" (notable): a test CA, a certificate and an `https` JWKS stub generated at test time, the CLI writing and re-reading the policy file inside the container; kept, because the round trip is what `--policy-out` promises (2026-12-11; narrowed in the handover pre-check, see Product Decisions).
- AC-27 "1,000 reports from 10 issuers within 20 s" (notable): may need tuning of key fetching before the PR passes; kept, because builds are what agents wait on and a slow key path would otherwise show only as timeouts in the combined deployment; measured through the CLI from the image since the pre-check (2026-12-11).
