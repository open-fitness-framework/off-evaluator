# QA Report: PROJ-8 Policy Drafts from Issuer Keys (#28)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** `e4a6477` (plus this report)

## Result
**Production-ready:** Yes
- Acceptance criteria: 27 of 27 passed; edge cases 9 of 9
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

How it was tested: `./mvnw -B spotless:check verify` (core and server tests, enforcer, Error Prone + NullAway, ArchUnit, coverage gates), the E2E suite against a locally started OVA (`java -Xmx600m -jar …-all.jar serve` with a local PostgreSQL 19, the E2E module's test gateway and stub OFC, `deploy/test-definitions/`), and the OVA's log lines. In CI the E2E suite runs against the image with `deploy/compose.test.yml`.

## Acceptance Criteria
- ✅ AC-1: sign-in as in PROJ-5; `ova:evaluate` alone → `403 ROLE_MISSING`, a bad token → `401`, no gateway → `503 GATEWAY_NOT_CONFIGURED`; the stub saw no request in any of these cases (`DraftApiTest.onlyPolicyAdministratorsMayDraftAndNothingIsFetchedOtherwise`, E2E).
- ✅ AC-2: `200 application/json`, `Cache-Control: no-store`, exactly `policy`, `notes`, `diff`; the organisation's policy list stays empty after a draft (server test, E2E).
- ✅ AC-3: `text/plain` → `415`; `application/json; charset=utf-8` accepted; 1 MiB + 1 byte → `413 DRAFT_TOO_LARGE`, with and without `Content-Length` (reading stops at the limit).
- ✅ AC-4, AC-5: the request members, `from` `jwks`/`ofc`/`base`, `kids`, `url`, `ArtifactRef`s with `sha-256` (`PolicyDraftsTest`).
- ✅ AC-6: `400 DRAFT_REQUEST_INVALID` with every violation at once (pointer and code): unknown/missing members, wrong types, non-`https` issuer, duplicate issuer, `from: base` without `base`, `url` with `ofc`, `url` with user information, another scheme or `http` for a host not allowlisted, duplicate `kids`, `kids` with `base`, policy-wide values checked by off-core (`INVALID_DURATION`, `WRONG_JSON_TYPE`, …); nothing fetched.
- ✅ AC-7: a base of another organisation → `404 POLICY_NOT_FOUND`, nothing fetched; a retired version works as base (server test).
- ✅ AC-8: JWKS at `url`, or at the issuer URI without its fragment (TLS stub saw `/frag/issuer` for `…/frag/issuer#x`).
- ✅ AC-9: `<OVA_OFC_BASE_URL>v1/issuers?issuer=<percent-encoded>`; listed → JWKS fetched at the issuer URI over TLS with the CA given as `OVA_FETCH_CA_FILE`; the entry's `jwksUrl` (pointing elsewhere) is never requested.
- ✅ AC-10: `from: base` keys are byte-for-byte the base's keys; nothing fetched for them.
- ✅ AC-11: RSA, invalid point, no `kid`, `urn:` kid, `alg: ES384`, `use: enc` are left out; EC P-256 with `https` kid, `alg` `ES256` or none, `use` `sig` or none are taken.
- ✅ AC-12: all usable keys without `kids`, exactly the listed ones with `kids`, in JWKS order; policy keys `{id, algorithm: ES256, key: {kty, crv, x, y}}` (`x5c`, `alg`, `use`, `kid` dropped).
- ✅ AC-13: `specVersion` `0.3-draft`, `type`, `id` from the request or the base, `version`, issuers in request order, no member beyond §8.2's core members.
- ✅ AC-14: request value, `null` → none, absent → the base's value (tested with `maxAssessmentAgeSeconds`, `evidenceAccess`, `allowedCoverage`).
- ✅ AC-15: an unlisted base issuer is removed; `diff` equals the answer of `POST /v1/policies/sha256/{hex}/diff` for the same policy (server test compares both JSON answers); `null` without base.
- ✅ AC-16: off-core accepts every draft; `policy` posted unchanged to `POST /v1/policies` answers `201` (server test, E2E); the same definition twice → `422 POLICY_INVALID`.
- ✅ AC-17: every note code with `issuer`, `kid`/`position`/`definition`; `KEY_NOT_SEEN_IN_OFC` not noted with `kidsTruncated`; `VERSION_IN_USE` without `issuer` for a stored `id` + `version`.
- ✅ AC-18: notes by issuer, then code order, then key position/definition order; `VERSION_IN_USE` last; no note stops a draft.
- ✅ AC-19: `422 DRAFT_FAILED` with every issue of every issuer at once: `JWKS_UNAVAILABLE` (`status` 404 and 302, `connection`, `refused`, `timeout`), `JWKS_TOO_LARGE`, `JWKS_INVALID`, `JWKS_PRIVATE_KEY`, `NO_USABLE_KEY`, `KID_NOT_FOUND`, `DUPLICATE_KID` (same JWKS for two issuers, twice in one JWKS, fetched and kept from the base), `OFC_NOT_CONFIGURED`, `OFC_UNAVAILABLE` (status, not the directory's JSON), `NOT_IN_OFC_DIRECTORY`, `NOT_IN_BASE`.
- ✅ AC-20: an unreachable store → `503 STORE_UNAVAILABLE` with `Retry-After`.
- ✅ AC-21: every fetch through PROJ-5's fetcher with its 256 KiB / 5 s defaults, allowlist and address checks (a public name resolving to 127.0.0.1 is `refused`), `OVA_FETCH_CA_FILE`, no redirects (302 → `status`).
- ✅ AC-22: two issuers with the same JWKS URL cause one request; every call fetches again.
- ✅ AC-23: 20 issuers with slow JWKS never had more than 8 requests waiting at once; with the call deadline shortened in the test, a hanging JWKS becomes `timeout` and the call returns at once (30 s in production).
- ✅ AC-24: the same request and answers give an equal outcome (policy bytes, notes, diff).
- ✅ AC-25: one line per fetch (`draft fetch source=jwks|ofc-directory scheme host path answer durationMs`) and one per call (`policy draft issuers keys notes outcome durationMs`); checked in the OVA log of the E2E run: no query string, key, token, organisation or request content.
- ✅ AC-26: `openapi.yaml` describes the endpoint, request, answer, every note and issue code, every problem and the "not trusted until published / no trust implied" wording; the three new codes are in `problems/catalogue.json` (the catalogue test checks code, catalogue and document agree); every answer in server and E2E tests is validated against the document.
- ✅ AC-27: E2E (`PolicyDraftE2eTest`, 5 tests, keys generated at test time and served on `e2e-gateway.test`): draft from `jwks` with the RSA note, `ofc` not listed, base keep/remove/diff, publishing unchanged, `DRAFT_FAILED` for an unreachable JWKS and a private key, `400`/`403`/`404`/`413`/`415`. The listed `ofc` issuer over `https` with `KEY_NOT_SEEN_IN_OFC` and `kidsTruncated` is covered by `DraftApiTest` against an in-process TLS stub whose CA and certificate are made by keytool at test time and handed over as `OVA_FETCH_CA_FILE`.

## Edge Cases
- ✅ EC-1: only RSA → `NO_USABLE_KEY`, no notes.
- ✅ EC-2: shared JWKS URL fetched once; same kids → `DUPLICATE_KID` for both; different `kids` → draft.
- ✅ EC-3: fragment dropped for the fetch, kept in the draft's `issuer`.
- ✅ EC-4: a base issuer listed `from: jwks` gets the JWKS's current keys; the diff lists the old key removed and the new one added (`PolicyDraftsTest`).
- ✅ EC-5: a retired base works; `VERSION_IN_USE` only when the new `version` is stored.
- ✅ EC-6: a listed RSA `kid` → `KID_NOT_FOUND`.
- ✅ EC-7: empty directory list → `NOT_IN_OFC_DIRECTORY`, no JWKS request.
- ✅ EC-8: `kid`, `alg`, `use`, `x5c` never reach the policy key.
- ✅ EC-9: drafts store nothing; publishing keeps PROJ-5's `409 VERSION_CONFLICT` (unchanged code path).

## Bugs
- None open. Found and fixed during the build: none in the product code; test-side corrections only.

## Security
- Only `ova:policy-admin` can make the OVA fetch URLs; every check (role, media type, size, request rules, base) runs before any fetch.
- SSRF: named URLs go through the one fetcher: `https`, or `http` only for allowlisted hosts; every resolved address checked (private, loopback, link-local refused unless allowlisted); no redirects; 256 KiB / 5 s per fetch, 8 at a time, 30 s per call.
- Untrusted content: JWKS and directory answers are parsed with off-core's strict parser; a private key member refuses the whole JWKS; no URL is taken from an answer (`jwksUrl` is ignored).
- Organisation isolation: base lookup and `VERSION_IN_USE` use the token's organisation only; a foreign digest is the same `404` as an unknown one.
- Logs and problems: no key, token, query string, organisation or request content. Violation pointers can echo a member name the caller sent; they are JSON-encoded, as for `POLICY_INVALID`.
- Memory: a call holds at most 100 answers of 256 KiB each (25 MiB worst case) and frees them when it ends; drafts are not counted in the evaluation byte budget (not required by the spec).
- No keys, certificates or tokens are committed; all are generated at test time (secret scan green).

## Automated Tests
- Unit/integration (core): `PolicyDraftsTest` (23 tests: keys, notes, issues, base and key rotation, OFC over TLS, limits, request rules), `FetchLocationTest` (named URLs, directory location).
- Server: `DraftApiTest` (6 tests against embedded PostgreSQL, the test gateway, a TLS stub with `OVA_FETCH_CA_FILE`), `OvaServerTest` (path list).
- E2E: `PolicyDraftE2eTest` (5 tests) green against a local OVA; the other E2E suites still green except the two that need Docker locally (health database stop, memory measurement), which run in CI against the image.

## Screenshots
None: the OVA has no user interface; the API answers are validated against `openapi.yaml` in the tests.
