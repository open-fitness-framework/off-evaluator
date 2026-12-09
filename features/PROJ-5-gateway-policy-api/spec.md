# PROJ-5: Gateway Authentication and Policy Administration API

**Status:** Planned
**Type:** Product
**Created:** 2026-12-09

## Dependencies
- PROJ-4 (trust policy store): its rules for adding, reading, newest version, retiring and the diff apply unchanged; this feature adds the lookups the API needs (a version by digest alone within an organisation, paged lists, one entry per policy with its newest version) and the indexes for them (AC-39)
- PROJ-2 (CI and test environment): `ova serve`, `openapi.yaml` served at `/openapi.json`, the E2E tests against the image

## User Stories
- As a policy administrator (a person in `off-ui` or a machine account) I want to publish a new version of my organisation's trust policy through the API so that evaluations can pin it.
- As a policy administrator I want to compare a candidate with a stored version before I save it, and to retire a version whose key has leaked.
- As an evaluator I want to list my organisation's policies and their versions so that I can pick the version to pin.
- As `off-ui` or a pipeline I want to check my token (`sub`, organisation, roles) before I act so that a wrong audience, a missing role or an expired token shows up before a real call fails.
- As the combined deployment I want the signed-in API closed unless the gateway is configured, and the public endpoints working either way.
- As a member of another organisation I see nothing of these policies.

## Out of Scope
- Evaluations: `POST /v1/evaluations` (PROJ-7) and `POST /v1/evaluations:build` (PROJ-11). This feature only reads the role `ova:evaluate` as a permission to read policies.
- Drafts from JWKS URLs and the OFC issuer directory (PROJ-8); open-trust policies (PROJ-12).
- The `gateway-jwks` health component (PROJ-3), which reads this feature's JWKS cache.
- JSON logs, the event catalogue and `X-Request-Id` (PROJ-13); metrics.
- Fetching from the OFC and from configured HTTPS locations, and the OFC's same-origin `308` (PROJ-6).
- The `ova policy` commands (PROJ-9).
- Accounts, OIDC flows, TLS termination, CORS and rate limits (gateway).
- Filters on the lists (by kind, by retired state); display names for policies; personal or default lists (off-design follow-up in the PRD).
- Nested claim paths (e.g. `realm_access.roles`).

## Acceptance Criteria

### Gateway configuration
- [ ] AC-1: Given `OVA_GATEWAY_ISSUER`, `OVA_GATEWAY_AUDIENCE` and `OVA_GATEWAY_JWKS_URL` are all set, when `ova serve` starts, then the gateway is on. Given only one or two of them, then `ova serve` exits with code `2` and names the missing settings. Given a JWKS URL that is not absolute, has a scheme other than `https` or `http`, or uses `http` for a host not on `OVA_FETCH_ALLOWED_HOSTS`, then `ova serve` exits with code `2`.
- [ ] AC-2: Given none of the three is set, when `ova serve` starts, then it starts, every signed-in endpoint answers `503 GATEWAY_NOT_CONFIGURED`, and `/livez`, `/readyz` and `/openapi.json` answer as before.

### Token check (every signed-in endpoint)
- [ ] AC-3: Given a request with `Authorization: Bearer <token>`, then the token is accepted only if all of these hold:
  - it is a compact JWS whose header is at most 8 KiB, names `alg` `ES256` (P-256) or `RS256` (key of at least 2048 bits) and a `kid`, and has none of `crit`, `jku`, `jwk`, `x5u` and `x5c` (other header members are ignored);
  - the gateway JWKS holds a key with that `kid` for that algorithm, and the signature verifies with it;
  - `iss` equals `OVA_GATEWAY_ISSUER`; `aud` equals `OVA_GATEWAY_AUDIENCE` or is an array containing it;
  - `exp` is present and not past, and `nbf`, if present, is not in the future, both with 60 s tolerance;
  - `sub` is a string of 1 to 255 characters that does not start with `erased:`;
  - the claim named by `OVA_GATEWAY_ORG_CLAIM` (default `org`) is a string of 1 to 255 characters.
- [ ] AC-4: Given a missing, malformed or refused token (any part of AC-3 fails, e.g. `alg` `none` or `HS256`, a `crit` header, a wrong audience, an expired token, no `org`), then the answer is `401 AUTHENTICATION_FAILED` with `WWW-Authenticate: Bearer`, the same problem whichever check failed. The failed check is logged; the token never is.
- [ ] AC-5: Given the claim named by `OVA_GATEWAY_ROLE_CLAIM` (default `roles`), then a role is held when the claim is an array with an element equal to the role's value, or a string whose space-separated values include it; matching is exact. The role values are `OVA_GATEWAY_EVALUATE_ROLE` (default `ova:evaluate`) and `OVA_GATEWAY_POLICY_ADMIN_ROLE` (default `ova:policy-admin`). Examples: `"ova:evaluate ova:policy-admin"` holds both; `["ova:evaluate"]` holds `ova:evaluate`; `"ova:evaluate-x"` holds none. A missing claim, or one of another type, holds no role and leaves the token valid.
- [ ] AC-6: Given a token, then no claim other than `iss`, `aud`, `exp`, `nbf`, `sub`, the organisation claim and the role claim is read, and no claim value except `sub` is logged.

### Gateway JWKS
- [ ] AC-7: Given the gateway is configured, then its JWKS is fetched in the background at start (the start never waits for it) and fetched again every 5 minutes; a token whose `kid` is not in the cached JWKS causes one extra fetch, at most one such fetch every 30 seconds.
- [ ] AC-8: Given a fetch fails, then tokens are checked against the last fetched copy while it is younger than `OVA_GATEWAY_JWKS_MAX_AGE` (default 1 hour). Given no copy, or only an older one, then every signed-in endpoint answers `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`; `/livez`, `/readyz` and `/openapi.json` are not affected.
- [ ] AC-9: Given the JWKS is fetched, then the controls of Section 13 apply:
  - the URL uses `https`, or `http` only for a host on `OVA_FETCH_ALLOWED_HOSTS`;
  - every resolved address is checked, and loopback, private, link-local, unique-local, unspecified and multicast addresses are refused unless the host is on `OVA_FETCH_ALLOWED_HOSTS`; the connection goes to the checked address;
  - no redirect is followed; a `3xx` answer is a failed fetch;
  - a response larger than 256 KiB or slower than 5 seconds is refused;
  - `OVA_FETCH_CA_FILE`, if set, adds the CA certificates of that PEM file to the JDK's for `https`.

  A refused fetch counts as a failed fetch (AC-8).
- [ ] AC-10: Given a fetched JWKS, then only public EC P-256 keys and public RSA keys of at least 2048 bits are used; a JWKS that is not a JSON object with a `keys` array, or that contains a private key member, is refused as a whole.

### Caller
- [ ] AC-11: Given a valid token, when `GET /v1/caller` is requested, then the answer is `200` JSON with `sub`, `organisation` and the two roles as `true`/`false`, also when the token holds neither role.

### Permissions and organisations
- [ ] AC-12: Given a valid token without either role, then every policy endpoint answers `403 ROLE_MISSING`. Given only `ova:evaluate`, then listing, reading and diffing work, and publishing and retiring answer `403 ROLE_MISSING`. Given `ova:policy-admin`, with or without `ova:evaluate`, then every policy endpoint works.
- [ ] AC-13: Given a token for organisation A, then every policy endpoint works only on A's policies: a digest that belongs to organisation B answers `404 POLICY_NOT_FOUND`, identical to a digest that exists nowhere, and no list shows anything of B.
- [ ] AC-14: Given version metadata (in lists and by digest), then the `sub`s of the change records ("added by", "retired by") are present only for callers holding `ova:policy-admin`; for other callers these members are absent.

### Listing
- [ ] AC-15: Given `GET /v1/policies`, then the answer lists one entry per policy `id` of the organisation, ordered by `id` (byte order), each with its newest version that is not retired (`version` and digest), or none when all are retired, and its number of versions, retired ones included.
- [ ] AC-16: Given `GET /v1/policies/versions?id=<policy id>`, then the answer lists that policy's versions newest first (publication order, never by `version` value), each with `version`, digest, size, kind, time added, whether it is retired and when, plus the `sub`s for policy administrators (AC-14). With `&version=<v>` it lists only that version. An unknown `id` or `version` gives `200` with an empty list.
- [ ] AC-17: Given either list, then it is paged: `limit` from 1 to 1000 (default 100), an opaque `cursor` from the previous page, and `next` only while more items follow. Reading all pages returns every item that existed when the first page was read exactly once, also when versions are published or retired in between.
- [ ] AC-18: Given a `limit` outside 1 to 1000, a malformed `cursor`, or a cursor made for another list or another query, or a missing `id` on `GET /v1/policies/versions`, then the answer is `400` with a problem code.

### Reading one version
- [ ] AC-19: Given `GET /v1/policies/sha256/{hex}`, then the answer is the version's metadata: policy `id`, `version`, digest, size, kind, time added, whether it is retired and when, plus the `sub`s for policy administrators.
- [ ] AC-20: Given `GET /v1/policies/sha256/{hex}/content`, then the answer is the stored bytes byte for byte as `application/json`; their SHA-256 equals `{hex}`.
- [ ] AC-21: Given a `{hex}` that is not 64 lowercase hexadecimal characters, then the answer is `400`; given an unknown one, `404 POLICY_NOT_FOUND`.

### Publishing
- [ ] AC-22: Given a policy administrator sends a valid policy as the body of `POST /v1/policies` with `Content-Type: application/json`, then the answer is `201` with `Location: /v1/policies/sha256/{hex}` and the version's metadata; its kind is `published`, "added by" is the token's `sub`, and `GET …/content` returns exactly the bytes sent.
- [ ] AC-23: Given the identical bytes of a version that is not retired are sent again, then the answer is `200` with that version's metadata, and nothing new is stored.
- [ ] AC-24: Given bytes with a policy `id` and `version` that are stored with other bytes, then the answer is `409 VERSION_CONFLICT` with the stored digest as a member.
- [ ] AC-25: Given the bytes of a retired version, then the answer is `409 POLICY_VERSION_RETIRED`.
- [ ] AC-26: Given bytes that off-core does not accept as a `TrustPolicy` (including another OFF type, such as a fitness profile), then the answer is `422 POLICY_INVALID` with `violations`: every violation at once, each with `pointer` and `code`, and the position in the bytes for JSON syntax errors. The answer contains no policy content.
- [ ] AC-27: Given a body larger than 16 MiB, with or without `Content-Length`, then the answer is `413 POLICY_TOO_LARGE` and nothing is stored.
- [ ] AC-28: Given a `Content-Type` other than `application/json` (parameters such as `charset=utf-8` allowed), then the answer is `415` with a problem code and nothing is stored.

### Retiring
- [ ] AC-29: Given a policy administrator calls `POST /v1/policies/sha256/{hex}/retire`, then the answer is `200` with the version's metadata, now retired with its time and "retired by", and `alreadyRetired` `false`; afterwards the version is no longer the newest of its policy. Given the version was already retired, then the answer is `200` with `alreadyRetired` `true`, and no change record is written.
- [ ] AC-30: Given an unknown digest, or one of another organisation, then retiring answers `404 POLICY_NOT_FOUND`.

### Diff
- [ ] AC-31: Given `GET /v1/policies/sha256/{hex}/diff?to=<hex>`, then the answer is `200` with the diff of the two stored versions as PROJ-4 defines it: whether the `id`s are the same, whether the digests are equal, and one entry per change with its kind (added, removed, changed, digest changed), location, old and new value, and a mark where a value comes from the specification's default.
- [ ] AC-32: Given `POST /v1/policies/sha256/{hex}/diff` with a candidate policy as the body, then the answer is `200` with the diff from the stored version to the candidate, and nothing is stored. An invalid candidate answers `422 POLICY_INVALID` (as AC-26), one over 16 MiB `413 POLICY_TOO_LARGE`, a wrong content type `415`.
- [ ] AC-33: Given an unknown or foreign digest on either side, then the diff answers `404 POLICY_NOT_FOUND`; a missing or malformed `to` answers `400`.

### Common rules
- [ ] AC-34: Given the policy store is unavailable, then every policy endpoint answers `503 STORE_UNAVAILABLE` with `Retry-After`; `GET /v1/caller` is not affected.
- [ ] AC-35: Given any error of this feature, then it is `application/problem+json` with a `type` under `https://open-fitness-framework.org/ova/problems/` ending in the problem code in kebab case, a fixed `title` and a `detail` that says what to do; it contains no token, request body or policy content. Every problem type is listed in a catalogue in resources and in `openapi.yaml`.
- [ ] AC-36: Given any response of a signed-in endpoint, then it carries `Cache-Control: no-store`.
- [ ] AC-37: Given `openapi.yaml`, then it describes every endpoint, parameter, response and problem of this feature with a bearer security scheme, and the E2E tests validate every response against it.
- [ ] AC-38: Given the E2E tests in the test environment, with ES256 and RS256 gateway keys generated at test time and no private key committed, then they cover `GET /v1/caller` with and without roles; publishing, listing, reading, diffing and retiring through the built image; and the answers `401`, `403`, `404`, `409`, `413` and `422`.
- [ ] AC-39: Given 100,000 versions of one organisation in embedded PostgreSQL, then the query plan of every list page and of every lookup by digest uses an index and no sequential scan.
- [ ] AC-40: Given `docs/operations.md`, then it lists the final names and defaults of every setting this feature reads.

## Edge Cases
- EC-1: Two policy administrators both save version `"5"` from version `"4"` at the same time → one gets `201`, the other `409 VERSION_CONFLICT`; nothing is overwritten.
- EC-2: A valid token while the cached JWKS is older than `OVA_GATEWAY_JWKS_MAX_AGE` → `503 GATEWAY_JWKS_UNAVAILABLE`, not `401`; nothing is stored.
- EC-3: The gateway rotates its key → a token with the new `kid` triggers one extra fetch and is accepted; once a fetched JWKS no longer holds the old `kid`, tokens with it get `401`.
- EC-4: An organisation claim of 256 characters, or an empty one → `401`.
- EC-5: A role string with several spaces between values (`"ova:evaluate  ova:policy-admin"`) → both roles; empty values are ignored.
- EC-6: A policy whose versions are all retired → listed in `GET /v1/policies` with no newest version.
- EC-7: A candidate identical to the stored version → `200` with "no change in content" and equal digests.
- EC-8: A policy `id` with `#`, `?` or `&` in it → it must be percent-encoded in the `id` query value and is then matched exactly.
- EC-9: The JWKS URL answers with a redirect → a failed fetch (AC-8); the redirect is not followed.

## Technical Requirements
- Routes, the token check and the problem details live in `off-evaluator-server`; the fetcher lives in the `fetch` package of `off-evaluator-core`, the only package that uses `java.net` (ArchUnit). PROJ-6 reuses this fetcher for the OFC and configured HTTPS locations.
- No JOSE library at runtime: JWT parsing and signature checks with the JDK's crypto; Nimbus JOSE+JWT in tests only.
- Settings: `OVA_GATEWAY_ISSUER`, `OVA_GATEWAY_AUDIENCE`, `OVA_GATEWAY_JWKS_URL`, `OVA_GATEWAY_ROLE_CLAIM`, `OVA_GATEWAY_ORG_CLAIM`, `OVA_GATEWAY_EVALUATE_ROLE`, `OVA_GATEWAY_POLICY_ADMIN_ROLE`, `OVA_GATEWAY_JWKS_MAX_AGE`, `OVA_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_CA_FILE`. `OVA_FETCH_CA_FILE` replaces the planned `OVA_OFC_CA_FILE`: one fetcher, one CA setting.
- `OVA_FETCH_ALLOWED_HOSTS` does not limit which public `https` hosts may be fetched; it only admits `http` and non-public addresses.
- The clock is injected, so that JWKS refresh, maximum age and token times are tested without waiting.
- Request bodies of publishing and diffing are limited to 16 MiB, the store's limit.
- Until PROJ-13, log lines are plain text; they never contain tokens, request bodies, policy content, claim values other than `sub`, or URL query strings (a URL is logged as scheme, host and path).

## Open Questions
- [ ] `off-ui` shows a policy by its `id` and `version`; display names for policies ("EUDR due diligence" in off-design) need store metadata and are left to the off-design alignment named in the PRD.

## Product Decisions
- Scope: gateway sign-in, the gateway JWKS cache with the OVA's one Section 13 fetcher (built here, reused by PROJ-6), `GET /v1/caller`, and the policy API on PROJ-4's store; no evaluations, drafts, health component or JSON logs (2026-12-09).
- Permissions: `GET /v1/caller` for any valid token; listing, reading and diffing for `ova:evaluate` or `ova:policy-admin`, because evaluators pick the policy they pin; publishing and retiring for `ova:policy-admin` only. `sub`s of change records only for policy administrators: data minimisation (2026-12-09).
- Endpoints: metadata under `/v1/policies/sha256/{hex}` and bytes at `…/content`, as in the OFC; within one organisation the digest alone identifies a version, because the policy `id` is part of the bytes. Policy `id`s appear only as query values, never in path segments. Diff of two stored versions, and of a stored version against a candidate for "Review changes" in `off-ui` (2026-12-09).
- Answers: `201`/`200` for new/already stored, `409` for a version conflict or a retired version, `422` with all violations, `413`, `415`; retiring is idempotent (`200` with `alreadyRetired`), so a client retrying after a timeout sees no error; empty lists are `200`, never `404` (2026-12-09).
- Paging: cursor paging on both lists as in the OFC (`limit` 1–1000, default 100), because open trust can create many versions; policies by `id`, versions newest first as on off-design's list page; retired versions included (2026-12-09).
- JWKS fetching: `https`, or `http` only for hosts on `OVA_FETCH_ALLOWED_HOSTS`, as the OFC in the same deployment does, so that the gateway can be reached inside the deployment and in CI; no redirects at all; 256 KiB and 5 s; one CA setting `OVA_FETCH_CA_FILE` for the whole fetcher. The PRD's "HTTPS only" becomes "HTTPS only, except for hosts on the allowlist" (2026-12-09).
- Token rules exactly as the OFC checks them, plus the OVA's `org` claim (required, else `401`) and roles as an array or a space-separated string; the stricter "only `alg`, `kid`, `typ`" header rule of the briefing is not used, so that the OVA never refuses a token its siblings accept (2026-12-09).
