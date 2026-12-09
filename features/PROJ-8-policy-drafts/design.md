# Design: PROJ-8 Policy Drafts from Issuer Keys

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- fetch                          PROJ-5's one Section 13 fetcher, unchanged controls; two new locations:
|   +-- Fetch location             "a URL an administrator named" (absolute, https or allowlisted http,
|                                  no user information; fetched without its fragment) and
|                                  "<OFC base>v1/issuers?issuer=<percent-encoded issuer>"
+-- policy                         PROJ-4's store and diff, plus the drafts:
    +-- Draft request reader       reads the JSON body strictly (off-core's parser: duplicate members
    |                              refused) and lists every violation with pointer and code
    +-- Draft fetches              one call's fetches: each URL at most once, at most 8 at a time,
    |                              256 KiB and 5 s each, 30 s for the whole call, nothing cached
    +-- JWKS reading               a JWKS with a private member is refused as a whole; every key is
    |                              usable or left out for the first rule it breaks (P-256, kid,
    |                              https kid, alg, use); usable keys reduced to kty, crv, x, y
    +-- Directory reading          the OFC's issuer entry: listed or not, its kids, kidsTruncated
    +-- Policy drafts              the one entry point: base lookup, keys per issuer, issues across
                                   all issuers (incl. duplicate kids), assembly, off-core check,
                                   notes in their fixed order, diff against the base

off-evaluator-server
+-- http/Draft API                 POST /v1/policies/drafts (sign-in, role ova:policy-admin)
|   +-- body                       application/json only, read up to 1 MiB
|   +-- answers                    200 {policy, notes, diff}; 400 / 404 / 413 / 415 / 422 / 503
|   +-- log                        one line per call: issuers, keys taken, notes, outcome
+-- resources
    +-- problems/catalogue.json    DRAFT_REQUEST_INVALID, DRAFT_TOO_LARGE, DRAFT_FAILED
    +-- openapi/openapi.yaml       the endpoint, request, answer, notes, issues and problems

off-evaluator-e2e
+-- issuer JWKS                    EC P-256 and RSA keys generated at test time, served by the test
|                                  gateway's server on the allowlisted e2e-gateway.test
+-- stub OFC                       answers v1/issuers with an empty list
+-- draft tests                    jwks, ofc not listed, base, publish, DRAFT_FAILED, 400/403/404/413/415
```

## B) Data Model
Nothing is stored: no policy version, no change record, no draft. In memory, for one call only:

- **Draft request:** `version`, `id` or `base` (a digest), up to 100 trusted issuers (each: `issuer`, where its keys come from — `jwks` with optional `url`, `ofc` or `base` — optional `kids`, and `allowedDefinitions`), and the four policy-wide members, each "set", "set to `null`" or "absent".
- **Fetched answers:** the bytes of each JWKS and directory answer (at most 256 KiB each), keyed by URL, so a URL named twice is fetched once. Dropped when the call ends.
- **Answer:**
  - `policy`: the assembled `TrustPolicy` (core members of §8.2 only);
  - `notes`: `issuer` (absent for `VERSION_IN_USE`), `code`, and `kid`, `position` or `definition` where it applies;
  - `diff`: PROJ-4's diff from the base to the draft (the same JSON as `POST /v1/policies/sha256/{hex}/diff`), or `null` without a base.
- **Failure (`422 DRAFT_FAILED`):** `issues`, each with `issuer`, `code` and, where it applies, `cause` (`timeout`, `connection`, `refused`, `status`), `status` (the HTTP status) and `kid`.

## C) Technical Decisions
- **The draft is built in the core, the server only translates.** The core service takes the organisation and the body's parsed JSON and returns "invalid request", "base not found", "failed with issues", "policy invalid" or "draft". The server maps these to `400`, `404`, `422 DRAFT_FAILED`, `422 POLICY_INVALID` and `200`. A store outage surfaces as the store's existing exception, which the signed-in API already answers with `503 STORE_UNAVAILABLE` and `Retry-After`.
- **Check everything before fetching.** Order: sign-in and role (PROJ-5) → media type (`415`) → size (`413`, reading stops at 1 MiB + 1 byte) → request rules (`400`, every violation at once) → base (`404`) → `VERSION_IN_USE` lookup → fetches. So no invalid, foreign or unauthorised call makes the OVA contact any URL.
- **Assembled as JSON, checked by off-core.** The draft is built as a JSON object (`specVersion`, `type`, `id`, `version`, `trustedIssuers`, then the policy-wide members), written in canonical form (JCS) and read back with off-core's `TrustPolicy` reader. Whatever off-core refuses (e.g. the same definition twice for one issuer) becomes `422 POLICY_INVALID` with every violation. The same bytes feed PROJ-4's differ, so the diff is exactly what `POST /v1/policies/sha256/{hex}/diff` shows for them, and posting `policy` to `POST /v1/policies` publishes it.
- **Base values copied as pinned.** For `from: base`, the issuer's `keys` array is copied from the base's JSON unchanged. Policy-wide members: the request's value if set, nothing if `null`, otherwise the base's value as stored. Extension members of the base are not carried over (spec: no extension members in drafts).
- **One rule per left-out key.** For each JWKS key in order: not an EC P-256 public key that off-core accepts → `KEY_NOT_P256`; then no `kid` → `KEY_WITHOUT_KID` (with `position`); then a `kid` that is not an absolute `https` URI → `KEY_KID_NOT_HTTPS`; then `alg` other than `ES256` → `KEY_ALG_NOT_ES256`; then `use` other than `sig` → `KEY_USE_NOT_SIG`. A note carries the `kid` when the key has a string `kid`, otherwise its `position`. Only `kty`, `crv`, `x`, `y` of a usable key are read into the policy; `x5c` and the like are never read.
- **A private member refuses the whole JWKS** (`d`, `p`, `q`, `dp`, `dq`, `qi`, `oth`, `k`), as for the gateway JWKS in PROJ-5.
- **Issues are collected, never short-circuited.** Every issuer is processed, then duplicate `kid`s are counted across all keys the draft would take (fetched and kept from the base); each issuer concerned gets one `DUPLICATE_KID` per `kid`. Any issue → `DRAFT_FAILED` with all of them and no notes (EC-1).
- **Fixed order.** Notes: by issuer in request order, then code in the order AC-17 lists them, then key position or definition order; `VERSION_IN_USE` (no issuer) comes last. Issues: by issuer in request order, then code in the order AC-19 lists them, then key order. Together with "nothing cached" this makes the same inputs give the same answer (AC-24).
- **Fetching.** Each fetch runs on a virtual thread through the one fetcher with its default 256 KiB and 5 s limits. A semaphore of 8 bounds one call's fetches; a per-call table of URL → pending answer makes the second issuer with the same URL wait for the first fetch. The call has a 30 s deadline: then every open fetch is cancelled and counts as `timeout`, and no new fetch starts. Mapping of fetch failures to `cause`: timeout → `timeout`; unresolvable host, refused connection, TLS or malformed answer → `connection`; URL or address refused by the Section 13 rules → `refused`; a redirect or any status other than `200` → `status` with the status. A JWKS over 256 KiB is `JWKS_TOO_LARGE`; a directory answer over the limit is `OFC_UNAVAILABLE` (an answer that is not the directory's JSON).
- **OFC directory.** `from: ofc` asks `<OVA_OFC_BASE_URL>v1/issuers?issuer=<issuer, percent-encoded as UTF-8>`. The answer must be a JSON object with an `items` array; the issuer's entry is the item whose `issuer` equals the issuer URI exactly, and must have `kids` (an array of objects with a string `kid`) and a boolean `kidsTruncated`, else `OFC_UNAVAILABLE`. No matching item → `NOT_IN_OFC_DIRECTORY` and no JWKS fetch (EC-7). Listed → the JWKS is fetched at the issuer URI without its fragment; the entry's `jwksUrl` is never read.
- **URLs stay in the fetch package.** The architecture test allows `java.net` only there; the drafts ask the fetch package for "a named URL" and "the directory URL of an issuer". These are the only two new ways to build a location, and neither takes a URL from an answer.
- **Request violations.** Codes in `violations`: `INVALID_JSON`, `WRONG_TYPE`, `MISSING_MEMBER`, `UNKNOWN_MEMBER`, `INVALID_VALUE` (an empty string or array, an out-of-range count, a value §8.2 does not allow, a malformed `ArtifactRef` or digest), `INVALID_URI` (not an absolute URI), `HTTPS_REQUIRED` (an issuer that is not `https`), `URL_NOT_ALLOWED` (user information, another scheme, or `http` for a host not on the allowlist), `DUPLICATE_ISSUER`, `DUPLICATE_KID` (inside `kids`), `BASE_REQUIRED` (`from: base` without `base`), `URL_WITHOUT_JWKS` (`url` with `from` other than `jwks`), `KIDS_WITH_BASE` (`kids` with `from: base`); for `ArtifactRef`s and policy-wide values, off-core's own violation codes (e.g. `INVALID_DIGEST`, `EMPTY_ARRAY`, `INVALID_ENUM_VALUE`). Each with the JSON pointer into the body.
- **Logs.** One line per fetch: `draft fetch source=jwks|ofc-directory scheme host path answer durationMs` (never the query string, so the issuer looked up never appears). One line per call: `policy draft issuers keys notes outcome` (outcome `draft` or the problem code). No key, token, organisation or request content.
- **Tests.** Core: a stub server on the JDK's built-in HTTP server (test scope) on allowlisted test host names, keys generated at test time (the JDK's `KeyPairGenerator`); the listed-`ofc` case against an in-process TLS stub whose CA and certificate are generated at test time and handed to the fetcher as extra certificates (the same way `OVA_FETCH_CA_FILE` does). Server: the endpoint with the test gateway, embedded PostgreSQL, and every answer validated against `openapi.yaml`. E2E: as AC-27.

## D) Dependencies
- No new packages. Test keys and certificates are generated with the JDK and with Nimbus (already in test scope); the TLS stub reuses the existing test helpers of the fetcher tests.

## E) Backend Needed?
Yes: an API endpoint that reads the policy store and fetches issuer keys on the administrator's behalf.

## F) Operations
- **New dependencies → health check:** none. Issuer JWKS URLs differ per draft and are not configuration; the OFC already has its `ofc` component (PROJ-3).
- **New state → `state`:** none; nothing is stored.
- **New secrets (names only):** none; all fetches are anonymous.
- **Settings:** none new. `docs/operations.md` already names the directory lookup at `<OVA_OFC_BASE_URL>v1/issuers` and the issuer JWKS; it is completed to say that both go through the one fetcher with the draft limits.
- **Feature flag:** none; the endpoint is open only to `ova:policy-admin` and stores nothing.
- **Test environment:** no change to `deploy/compose.test.yml`: the E2E JWKS are served on the already allowlisted `e2e-gateway.test`, the stub OFC on `e2e-ofc.test`.

## Decision Log
- **Decision:** assemble the draft as JSON and validate it with off-core's reader | **Alternative:** build it with off-core's model builders | **Trade-off:** one extra parse, but violations come with pointers exactly as for `POST /v1/policies`, and the diff uses the same bytes (2026-12-09)
- **Decision:** copy the base's `keys` and policy-wide values as raw JSON | **Alternative:** re-create them from off-core's model | **Trade-off:** keeps exactly what was pinned; extension members of the base are dropped on purpose (2026-12-09)
- **Decision:** `VERSION_IN_USE` sorted after all issuer notes | **Alternative:** first | **Trade-off:** AC-18 orders by issuer and this note has none; last keeps the issuer notes in request order from the top (2026-12-09)
- **Decision:** with `kids`, a JWKS without any usable key is reported as `NO_USABLE_KEY` only, not also `KID_NOT_FOUND` per listed `kid` | **Alternative:** both | **Trade-off:** one clear issue for "nothing usable here" (EC-1); `KID_NOT_FOUND` stays for a JWKS that has usable keys but not the listed one (EC-6) (2026-12-09)
- **Decision:** policy-wide values checked in the request (`400`) by off-core's own `TrustPolicy` reader on a probe policy that holds only that member, keeping the violations under that member | **Alternative:** a second copy of §8.2's rules in the request reader | **Trade-off:** a slightly indirect check, but one source of truth for §8.2 and nothing fetched for such a value (2026-12-09)
