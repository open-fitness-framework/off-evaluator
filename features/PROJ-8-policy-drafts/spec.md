# PROJ-8: Policy Drafts from Issuer Keys

**Status:** Planned
**Type:** Product
**Created:** 2026-12-09

## Dependencies
- PROJ-5 (gateway authentication and policy API): sign-in, the role `ova:policy-admin`, the one fetcher with the Section 13 controls, problem details and the problem catalogue; publishing (`POST /v1/policies`) and diffing stay as they are
- PROJ-4 (trust policy store): reading a stored version of the organisation (also a retired one), whether an `id` and `version` are stored, and the diff between a stored version and a candidate
- PROJ-6 (resolvers): `OVA_OFC_BASE_URL`, `OVA_FETCH_ALLOWED_HOSTS` and `OVA_FETCH_CA_FILE`, and the rule that no URL is taken from an answer
- PROJ-7 (evaluation): the supported definitions of this OVA, for the note `DEFINITION_NOT_SUPPORTED`
- PROJ-2 (CI and test environment): the E2E run and its stub hosts
- The OFC's issuer directory (off-catalogue PROJ-9): `GET /v1/issuers?issuer=<uri>` with `kids` and `kidsTruncated`

## User Stories
- As a policy administrator (a person in `off-ui` or a machine account) I want the OVA to build a new version of my organisation's trust policy from the issuers I pick and the definitions I allow them, with their current public keys, so that I do not copy keys by hand.
- As a policy administrator I want to see which keys were left out and why, which keys the OFC has never seen in a report, and which definitions this OVA does not support, so that I can check them before I publish.
- As a policy administrator I want the draft compared with the version it replaces so that I see exactly what changes before I publish it.
- As a policy administrator I want to remove an issuer or a key after a key leak, keeping every other issuer's keys exactly as pinned, so that the new version trusts nothing new.

## Out of Scope
- Storing drafts, editing them on the server, or publishing in the same call; publishing stays `POST /v1/policies` (PROJ-5).
- Automatic updates, key rotation without an administrator, or notifications about changed JWKS.
- Open trust: a policy generated from the whole issuer directory at evaluation time (PROJ-12).
- `ova policy import` and other CLI commands (PROJ-9).
- Browsing or searching the OFC issuer directory through the OVA (`off-ui` calls the OFC directly).
- Confirming keys out of band; suggesting `allowedDefinitions` (for example from an issuer's reports).
- Keys other than EC P-256 (`ES256`), and extension members (E1 to E5) in drafts.

## Acceptance Criteria

### Calling a draft
- [ ] AC-1: Given `POST /v1/policies/drafts`, then sign-in works as in PROJ-5 (`503 GATEWAY_NOT_CONFIGURED`, `401 AUTHENTICATION_FAILED`, `503 GATEWAY_JWKS_UNAVAILABLE`), and only a caller holding `ova:policy-admin` may call it; `ova:evaluate` alone answers `403 ROLE_MISSING`. In none of these cases is anything fetched.
- [ ] AC-2: Given a valid call, then the answer is `200` `application/json` with `Cache-Control: no-store` and exactly the members `policy`, `notes` and `diff`, and nothing is stored: no policy version, no change record, no draft.
- [ ] AC-3: Given a body with a `Content-Type` other than `application/json` (parameters such as `charset` allowed), then the answer is `415 UNSUPPORTED_MEDIA_TYPE`; given a body larger than 1 MiB, then reading stops at the limit and the answer is `413 DRAFT_TOO_LARGE`.

### The request
- [ ] AC-4: Given the body, then it is a JSON object with exactly these members: `version` (required, a non-empty string), `id` (an absolute URI; required without `base`), `base` (optional, 64 lowercase hexadecimal characters: the digest of a stored version), `trustedIssuers` (required, 1 to 100 entries), and optionally `allowedMethods`, `maxAssessmentAgeSeconds`, `allowedCoverage` and `evidenceAccess` (each a value as §8.2 allows, or `null`).
- [ ] AC-5: Given an entry of `trustedIssuers`, then it has exactly `issuer` (a URI), `keys` and `allowedDefinitions` (1 or more `ArtifactRef`s: `id` and `digest` with `algorithm` `sha-256` and 64 lowercase hexadecimal characters); `keys` has `from` (`jwks`, `ofc` or `base`), and with `jwks` or `ofc` optionally `kids` (a non-empty array of distinct strings), with `jwks` optionally `url`.
- [ ] AC-6: Given a body that breaks AC-4 or AC-5 (not JSON, not an object, an unknown or missing member, a wrong type), or an `issuer` that is not an absolute `https` URI (§8.2), the same `issuer` twice, `from: base` without `base`, `url` with `from` other than `jwks`, or a `url` that is not absolute, has user information, or uses a scheme other than `https` (`http` is allowed only for a host on `OVA_FETCH_ALLOWED_HOSTS`), then the answer is `400 DRAFT_REQUEST_INVALID` with `violations`: every violation at once, each with `pointer` and `code`; nothing is fetched.
- [ ] AC-7: Given a `base` that is not a version of the caller's organisation, then the answer is `404 POLICY_NOT_FOUND`, the same as for a digest that exists nowhere; nothing is fetched. A retired version may be the base.

### Keys
- [ ] AC-8: Given `from: jwks`, then the OVA fetches the JWKS at `url`, or at the issuer URI when `url` is absent, each without its fragment.
- [ ] AC-9: Given `from: ofc` and `OVA_OFC_BASE_URL` set, then the OVA asks `<OVA_OFC_BASE_URL>v1/issuers?issuer=<issuer URI, percent-encoded>`; when the directory lists the issuer (the answer is a JSON object whose `items` array holds the issuer's entry, with `kids`, each item having a `kid`, and `kidsTruncated`), it fetches the JWKS at the issuer URI without its fragment. The directory's `jwksUrl` is never followed.
- [ ] AC-10: Given `from: base`, then the issuer's `keys` are taken exactly as pinned in the base version, and nothing is fetched for it.
- [ ] AC-11: Given a fetched JWKS, then a key is usable when it is a public EC key on P-256 (`kty` `EC`, `crv` `P-256`, `x` and `y` that off-core accepts as a P-256 public key), has a `kid`, its `kid` is an absolute `https` URI (a fragment is allowed; off-core accepts only such key ids in a policy), it has no `alg` or `alg` `ES256`, and no `use` or `use` `sig`. Every other key is left out with a note (AC-17).
- [ ] AC-12: Given the usable keys of an issuer, then without `kids` all of them are taken, and with `kids` exactly the listed ones; each becomes a policy key with `id` = the `kid`, `algorithm` `ES256` and `key` reduced to `kty`, `crv`, `x` and `y`, in JWKS order.

### The draft
- [ ] AC-13: Given a valid call, then `policy` is a `TrustPolicy` (`specVersion` `0.3-draft`, `type` `TrustPolicy`) with `id` (the request's, otherwise the base's), the request's `version`, `trustedIssuers` in request order with the keys of AC-10 or AC-12 and the request's `allowedDefinitions`, and no member beyond §8.2's core members.
- [ ] AC-14: Given a policy-wide member (`allowedMethods`, `maxAssessmentAgeSeconds`, `allowedCoverage`, `evidenceAccess`), then the draft has the request's value when the request sets one, none when the request sets `null`, and otherwise the base's value, or none without a base.
- [ ] AC-15: Given a base, then an issuer of the base that the request does not list is not in the draft, and `diff` is the diff from the base to the draft as PROJ-4 defines it (as `POST /v1/policies/sha256/{hex}/diff` gives it); without a base, `diff` is `null`.
- [ ] AC-16: Given the draft, then off-core accepts it as a `TrustPolicy`, and posting `policy` unchanged as the body of `POST /v1/policies` publishes it (unless `VERSION_IN_USE` applies). Given off-core does not accept the assembled policy for a reason AC-6 does not catch (e.g. the same definition twice in one issuer's `allowedDefinitions`), then the answer is `422 POLICY_INVALID` with every violation, as in PROJ-5.

### Notes
- [ ] AC-17: Given a draft, then `notes` lists, each with `issuer` and `code`, and `kid`, `position` or `definition` where it applies:
  - `KEY_NOT_P256`, `KEY_WITHOUT_KID`, `KEY_KID_NOT_HTTPS`, `KEY_ALG_NOT_ES256`, `KEY_USE_NOT_SIG` for a key left out (one note per key, for the first rule of AC-11 it breaks, in that order), with its `kid`, or for a key without one its `position` in the JWKS `keys` array (from 0);
  - `KEY_NOT_SEEN_IN_OFC` for a key taken for a `from: ofc` issuer whose `kid` is not in the directory's `kids`, unless the directory says `kidsTruncated`;
  - `DEFINITION_NOT_SUPPORTED` for an allowed definition that is not among this OVA's supported definitions (PROJ-7);
  - `VERSION_IN_USE` (without `issuer`) when the caller's organisation already stores a version with the draft's `id` and `version`, retired or not.
- [ ] AC-18: Given notes, then they are ordered by issuer in request order, then by the order of AC-17, then by key position or definition order; no note stops the draft.

### Failures
- [ ] AC-19: Given any issuer cannot be completed, then the answer is `422 DRAFT_FAILED` with `issues`: every issue of every issuer at once, each with `issuer` and `code`, and no draft. Codes:
  - `JWKS_UNAVAILABLE` with `cause` (`timeout`, `connection`, `refused`, or `status` with the HTTP status as an integer);
  - `JWKS_TOO_LARGE` (more than 256 KiB), `JWKS_INVALID` (not a JSON object with a `keys` array), `JWKS_PRIVATE_KEY` (any key has a private member such as `d`; the whole JWKS is refused);
  - `NO_USABLE_KEY` (no usable key left), `KID_NOT_FOUND` with `kid` (a listed `kid` that is not among the usable keys), `DUPLICATE_KID` with `kid` (a `kid` the draft would take twice, because off-core requires every key id to occur once in a policy: twice in one JWKS, for two issuers, or once fetched and once kept from the base; reported for each issuer concerned);
  - `OFC_NOT_CONFIGURED`, `OFC_UNAVAILABLE` (with `cause` as above, or an answer that is not the directory's JSON), `NOT_IN_OFC_DIRECTORY`;
  - `NOT_IN_BASE` (a `from: base` issuer that the base does not have).
- [ ] AC-20: Given the policy store cannot be reached while a draft needs it (the base, `VERSION_IN_USE`), then the answer is `503 STORE_UNAVAILABLE` with `Retry-After`.

### Fetching and limits
- [ ] AC-21: Given any fetch of this feature (JWKS and directory), then it goes through PROJ-5's fetcher with all its controls (`https`, or `http` only for a host on `OVA_FETCH_ALLOWED_HOSTS`; address checks; the connection to the checked address; no redirects; `OVA_FETCH_CA_FILE`), at most 256 KiB and 5 seconds each; a redirect answer is `JWKS_UNAVAILABLE` (or `OFC_UNAVAILABLE`) with `cause` `status`.
- [ ] AC-22: Given a draft, then nothing is cached: every call fetches the JWKS and directory entries it needs again, and the same URL is fetched at most once per call (two issuers with the same JWKS URL share one fetch).
- [ ] AC-23: Given a draft with many issuers, then at most 8 fetches run at the same time, and the call answers within 30 seconds; a fetch still open then counts as `JWKS_UNAVAILABLE` (or `OFC_UNAVAILABLE`) with `cause` `timeout`.
- [ ] AC-24: Given the same request and the same JWKS and directory answers, then the draft, its notes and its diff are the same on every call.

### Logging, API description and tests
- [ ] AC-25: Given a draft, then the OVA logs one line per fetch (source `jwks` or `ofc-directory`, scheme, host, path, answer, duration in milliseconds) and one line per call (number of issuers, keys taken, notes, the outcome or problem code). No line holds a query string, a key, a token, the organisation or request content.
- [ ] AC-26: Given `openapi.yaml`, then it describes `POST /v1/policies/drafts` with its request, the `200` answer with `policy`, `notes` and `diff`, every note and issue code, and every problem; its description says that a draft is not trusted until an administrator publishes it, and that fetching or listing a key implies no trust. The new problem codes (`DRAFT_REQUEST_INVALID`, `DRAFT_TOO_LARGE`, `DRAFT_FAILED`) are in the problem catalogue.
- [ ] AC-27: Given the E2E tests in CI, with issuer keys (EC P-256 with `https` `kid`s, and one RSA key) generated at test time and served as JWKS over `http` by the E2E run on an allowlisted host (drafts name it as `url`), and the stub OFC (`e2e-ofc.test`) answering `v1/issuers`, then they cover: a draft from `jwks` with a note for the RSA key; `from: ofc` for an issuer the directory does not list (`NOT_IN_OFC_DIRECTORY`); a draft with a base that keeps one issuer `from: base`, removes another and shows the diff; publishing the draft unchanged with `POST /v1/policies`; `DRAFT_FAILED` for an unreachable JWKS and a JWKS with a private key; `400`, `403`, `404`, `413` and `415`. Every response is validated against `openapi.yaml`. A draft `from: ofc` for a listed issuer, which fetches its JWKS at the `https` issuer URI, is covered by the server's integration tests instead, against an in-process TLS stub whose certificate and CA are generated at test time and given as `OVA_FETCH_CA_FILE`, including `KEY_NOT_SEEN_IN_OFC` and the `kidsTruncated` case.

## Edge Cases
- EC-1: The JWKS has no usable key but other keys (e.g. only RSA) → `DRAFT_FAILED` with `NO_USABLE_KEY` for that issuer; the left-out keys are not reported as notes, because there is no draft.
- EC-2: The same JWKS URL serves two issuers → fetched once (AC-22); each issuer gets its own notes. When both would take the same `kid`, the draft fails with `DUPLICATE_KID` for both, unless `kids` gives each issuer different keys.
- EC-3: The issuer URI has a fragment (e.g. `https://a.example/issuer#x`) → the JWKS is fetched without it; the `issuer` in the draft keeps it exactly.
- EC-4: An issuer of the base is listed `from: jwks` → its keys are replaced by the JWKS's current usable keys; the diff shows each key added or removed.
- EC-5: The base is retired → it can be the base; the draft is a new version and `VERSION_IN_USE` is noted only if the new `version` is stored.
- EC-6: `kids` lists a key that the JWKS has but that is not usable (e.g. RSA) → `KID_NOT_FOUND` for that `kid`.
- EC-7: The OFC directory answers with an empty list → `NOT_IN_OFC_DIRECTORY`; the OVA does not fetch the issuer URI for that issuer.
- EC-8: A JWKS key has extra members (`kid`, `alg`, `use`, `x5c`, `ext`, …) → the policy key keeps only `kty`, `crv`, `x` and `y`; `x5c` and the like are never read.
- EC-9: Two calls build drafts for the same `id` and `version` at the same time → both answer; whichever is published first is stored, and the other answers `409 VERSION_CONFLICT` on publishing (PROJ-5).

## Technical Requirements (optional)
- No new settings. `docs/operations.md` says that policy drafts read the OFC issuer directory at `<OVA_OFC_BASE_URL>v1/issuers` and fetch issuer JWKS through the fetcher.
- The draft is built in `off-evaluator-core` (`policy` package) and validated with off-core; the HTTP adapter only translates.
- No private key, JWKS with a private key, or JWS is committed; test keys are generated at test time.

## Open Questions
- [ ] _none_

## Product Decisions
- A draft is stateless: one call builds the next version from the administrator's choices and stores nothing; publishing stays `POST /v1/policies`, so a key is trusted only when an administrator publishes it (2026-12-09).
- Keys per issuer come from a JWKS URL (by default the issuer URI), from the OFC issuer directory, or exactly as pinned in a base version; an issuer of the base that is not listed is removed. This covers adding an issuer, a key rotation and removing a key after a leak (2026-12-09).
- `from: ofc` uses the directory only to confirm that the issuer has reports in the catalogue and which keys signed them; the JWKS is fetched at the issuer URI, as the OFC does, and the directory's `jwksUrl` is never followed, because no URL is taken from an answer (PROJ-6) (2026-12-09).
- Only EC P-256 public keys with a `kid` that is an `https` URI, used as `ES256` (§8.2, and off-core's rules for policy keys, which also need every key id to be unique in the policy); every other key is left out with a note, and a JWKS with a private key is refused as a whole, as for the gateway JWKS (PROJ-5) (2026-12-09).
- Notes do not stop a draft; anything that would leave a listed issuer without the keys asked for fails the whole draft with every issue listed, because dropping an issuer would silently change who is trusted (2026-12-09).
- `DEFINITION_NOT_SUPPORTED` makes a policy that allows a definition this OVA cannot check visible before publishing; it is a note, not an error, because another OVA may support it (2026-12-09).
- No caching of JWKS for drafts, so a key rotation shows up in the next draft; at most 100 issuers, 8 fetches at a time, 30 seconds per call, 256 KiB and 5 seconds per fetch (2026-12-09).
- Drafts are for `ova:policy-admin` only, because a draft makes the OVA fetch URLs the caller names (2026-12-09).
