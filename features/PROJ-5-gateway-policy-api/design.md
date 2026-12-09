# Design: PROJ-5 Gateway Authentication and Policy Administration API

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- fetch                        the OVA's one Section 13 fetcher (the only package that uses java.net)
|   +-- Fetch rules              https, or http only for allowlisted hosts; allowlist; extra CA file
|   +-- Address check            every resolved address checked; private, loopback, link-local,
|   |                            unique-local, unspecified and multicast refused unless allowlisted
|   +-- Fetcher                  connects to the checked address, one GET, no redirects,
|                                256 KiB and 5 s, answers "fetched" or "failed (reason)"
+-- policy                       PROJ-4's store, plus:
|   +-- lookups by digest        a version (and its bytes) by digest alone within an organisation
|   +-- paged lists              policies by id (newest not retired version, number of versions),
|   |                            versions of one policy newest first, keyset paging
|   +-- violations               carry off-core's position (byte offset, line, column)
+-- resources/db/migration
    +-- V2 policy API indexes    indexes for the lookups and lists

off-evaluator-server
+-- config                       gateway settings (all or none), fetch settings, max age
+-- gateway                      gateway sign-in
|   +-- Gateway keys             JWKS cache: background fetch at start and every 5 min,
|   |                            one extra fetch per 30 s for an unknown kid, max age
|   +-- JWKS reader              only public EC P-256 and RSA >= 2048 keys; private members refuse all
|   +-- Token verifier           compact JWS, header rules, ES256/RS256 with the JDK's crypto,
|   |                            iss, aud, exp/nbf (60 s), sub, organisation, roles
|   +-- Caller                   sub, organisation, the two roles
+-- http
|   +-- Problems                 problem details from the catalogue in resources
|   +-- Sign-in filter           503 not configured / 503 JWKS unavailable / 401 / Cache-Control
|   +-- Caller route             GET /v1/caller
|   +-- Policy routes            list, versions, read, content, publish, retire, diff (stored, candidate)
|   +-- Cursors                  opaque cursor bound to its list and query
+-- resources
    +-- problems/catalogue.json  every problem code: status, type, title, detail
    +-- openapi/openapi.yaml     every endpoint, parameter, response and problem, bearer scheme

off-evaluator-e2e
+-- test gateway                 ES256 and RS256 keys generated at test time, JWKS served over http
+-- OpenAPI response check       every answer validated against openapi.yaml
+-- policy API tests             caller, publish, list, read, diff, retire, 401/403/404/409/413/422
```

## B) Data Model
No new tables. The existing `policy_version` and `policy_change` tables of PROJ-4 stay as they are; migration V2 only adds indexes:
- organisation + digest: a version by digest alone (the digest identifies a version within an organisation, because the policy `id` is part of the bytes);
- organisation + policy `id` in byte order: the list of policies, one entry per `id`, read with a "skip to the next id" scan so it stays fast with many versions per policy;
- organisation + policy `id` + publication order: the versions of one policy, newest first;
- the same, only for versions that are not retired: the newest version of a policy.

Paging uses keysets, not offsets: the policy list continues after the last policy `id`, the version list continues before the last publication number. New versions always get a higher publication number and retiring changes no order, so every version that existed when the first page was read comes exactly once.

The cursor is opaque to callers (base64url). It holds the list it belongs to, a fingerprint of the query (policy `id` and `version` filter) and the position. A cursor of another list or query, or a damaged one, is a `400`.

The gateway JWKS is held in memory only: the usable keys and the time they were fetched.

## C) Technical Decisions
- **One fetcher in the core.** It resolves the host itself, checks every address, and opens a plain socket to the checked address (TLS on top for `https`, with the host name for SNI and certificate checks). It sends one `GET`, reads at most 256 KiB within 5 s overall and treats any `3xx` or other non-`2xx` answer as a failure. Not the JDK `HttpClient`, because it cannot be pinned to the checked address. The extra CA file is added to the JDK's trusted certificates. The host resolver is injected so tests can point names at local servers. PROJ-6 reuses it.
- **JWT with the JDK only.** The token is split into its three parts, the header and the claims are read with off-core's strict JSON parser (duplicate members refused). ES256 is checked with the JDK's P1363 signature format (64 bytes), RS256 with `SHA256withRSA`. EC keys are checked to lie on the P-256 curve before use.
- **Order of the checks:** no gateway → `503 GATEWAY_NOT_CONFIGURED`; a token that cannot be read or breaks a header rule → `401`; no JWKS copy younger than the maximum age (after the one allowed extra fetch) → `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`; unknown key, bad signature or a failed claim → `401`. So a valid token never gets `401` only because the JWKS is stale (EC-2). Every `401` is the same problem with `WWW-Authenticate: Bearer`; the log line names only the failed check.
- **JWKS refresh.** A background thread fetches at start (the start never waits) and every 5 minutes. A token with an unknown `kid` (or no copy at all) causes one extra fetch, done while the request waits, at most once per 30 s; other requests wait for that fetch instead of starting their own. A copy is used while younger than `OVA_GATEWAY_JWKS_MAX_AGE`. A failed or refused fetch keeps the last copy. The clock is injected, so tests move time instead of waiting.
- **JWKS reading.** Not a JSON object with a `keys` array, a key that is not an object, or any private key member (`d`, `p`, `q`, `dp`, `dq`, `qi`, `oth`, `k`) → the whole JWKS is refused (a failed fetch). Keys of other types or curves, RSA keys under 2048 bits, keys without `kid`, or with `use` other than `sig` are skipped.
- **Roles and organisation.** Only `iss`, `aud`, `exp`, `nbf`, `sub`, the organisation claim and the role claim are read. Roles match exactly, from an array or a space-separated string. The organisation and `sub` follow the store's rules (1 to 255 characters; `sub` not `erased:`).
- **Permissions in the routes.** `/v1/caller` needs any valid token. Reading, listing and diffing need `ova:evaluate` or `ova:policy-admin`; publishing and retiring need `ova:policy-admin`; otherwise `403 ROLE_MISSING`. Every store call passes the token's organisation, so another organisation's digest is the same `404` as an unknown one. The `sub`s of change records are only written into answers for policy administrators.
- **Request bodies.** Publishing and the candidate diff check the content type first (`application/json` with parameters allowed, else `415`), then read the body as a stream up to 16 MiB: a larger `Content-Length` is refused before reading, a body without it is refused as soon as it passes 16 MiB (`413`). Nothing is stored in either case. Jetty's request header limit is raised to 16 KiB so that a token with an 8 KiB header fits.
- **Problem details from one catalogue.** `problems/catalogue.json` in the server's resources lists every code with status, title and detail; the type is `https://open-fitness-framework.org/ova/problems/` plus the code in kebab case. A test checks that every code the code uses is in the catalogue and in `openapi.yaml`. Problems never contain tokens, bodies or policy content; `POLICY_INVALID` lists violations with pointer, code and, for JSON errors, the position. `STORE_UNAVAILABLE` and `GATEWAY_JWKS_UNAVAILABLE` carry `Retry-After`. Unexpected errors become `500 INTERNAL_ERROR` without details.
- **Every signed-in answer** (also errors) carries `Cache-Control: no-store`.
- **Digests in answers** use the specification's form `{"algorithm": "sha-256", "value": "<hex>"}`; paths use `/v1/policies/sha256/{hex}` as in the OFC.
- **Logs** stay plain text until PROJ-13 (Logback). They name the failed token check or the fetch failure, and a URL only as scheme, host and path; never a token, claim value other than `sub`, body or policy content.
- **E2E gateway.** The E2E tests generate an ES256 and an RS256 key pair at start, serve the JWKS over `http` on a fixed port of the CI runner, and sign their tokens. `deploy/compose.test.yml` gives the OVA the gateway settings, maps a test host name to the runner (`host-gateway`) and puts that name on `OVA_FETCH_ALLOWED_HOSTS`. The first token makes the OVA fetch the JWKS (unknown `kid`). No key or token is committed.
- **Query plans.** A test fills embedded PostgreSQL with 100,000 versions of one organisation, runs `ANALYZE` and checks with `EXPLAIN` that every list page and every lookup by digest uses an index and no sequential scan.
- **Configuration errors** (only some gateway settings, a JWKS URL that is not absolute, not `https`/`http`, or `http` for a host not allowlisted, a bad maximum age or CA file) make `ova serve` exit with `2` and name the setting.

## D) Dependencies
- `ch.qos.logback:logback-classic` in `off-evaluator-server` (planned in `docs/stack.md`): plain text log lines until PROJ-13
- `com.tngtech.archunit:archunit-junit5` (test, core): `java.net` only in `fetch`, no HTTP framework in the core
- `com.nimbusds:nimbus-jose-jwt` (test only, server and E2E): signs test tokens with keys generated at test time
- `com.networknt:json-schema-validator` (test, server): the server tests validate answers against `openapi.yaml` as the E2E tests do
- No JOSE library at runtime.

## E) Backend Needed?
Yes, because the API checks gateway tokens and reads and writes the shared policy store.

## F) Operations
- **New dependencies → health check:** the gateway JWKS; its component `gateway-jwks` (not critical) is already listed in `health.components` and is built by PROJ-3, which reads this feature's cache.
- **New state → `state`:** none; indexes in the existing `ova` database; the JWKS cache is in memory.
- **New secrets (names only):** none. New settings (not secret) are listed in `docs/operations.md`, section 6, with their defaults: the gateway settings, `OVA_GATEWAY_JWKS_MAX_AGE` (ISO 8601 duration or seconds, default `PT1H`), `OVA_FETCH_ALLOWED_HOSTS` (comma-separated host names), `OVA_FETCH_CA_FILE` (replaces `OVA_OFC_CA_FILE`).
- **Feature flag:** none; the signed-in API stays closed until the gateway is configured.
- **Test environment:** `deploy/compose.test.yml` gets the gateway settings and the test host name for the E2E JWKS.

## Decision Log
- **Decision:** keyset paging with an opaque cursor bound to list and query | **Alternative:** offset paging | **Trade-off:** no "jump to page n", but every item exactly once while versions are published or retired, and fast with 100,000 versions (2026-12-09)
- **Decision:** the extra JWKS fetch for an unknown `kid` runs while the request waits | **Alternative:** fetch in the background and answer `401` now | **Trade-off:** one request can take up to 5 s longer, but a token after a key rotation is accepted at once (EC-3) (2026-12-09)
- **Decision:** a structurally bad token is `401` even when no JWKS copy is available | **Alternative:** `503` first for every request | **Trade-off:** a garbage token never looks like an outage; a well-formed token still gets `503` while the JWKS is unavailable (EC-2) (2026-12-09)
- **Decision:** lookups and retiring by digest look up the policy `id` first, then use PROJ-4's operations | **Alternative:** a new reference type in the store | **Trade-off:** one extra indexed query, but PROJ-4's rules and transactions stay unchanged (2026-12-09)
- **Decision:** `OVA_GATEWAY_JWKS_MAX_AGE` accepts an ISO 8601 duration or whole seconds | **Alternative:** seconds only | **Trade-off:** two forms to document, but `PT1H` reads clearly and plain numbers still work (2026-12-09)
- **Decision:** the E2E JWKS is served by the test process on the CI runner, reached through `host-gateway` | **Alternative:** a JWKS file in a compose service | **Trade-off:** depends on the runner's Docker host mapping, but keys stay generated at test time and nothing is committed (2026-12-09)

## Implementation

- **Core:** the Section 13 fetcher lives in `off-evaluator-core` (`fetch` package, no HTTP framework): raw sockets pinned to the checked address, TLS with the JDK trust store plus `OVA_FETCH_CA_FILE`, 256 KiB and 5 s limits, no redirects. The store gained lookups by digest, paged lists (`policies`, `versions`) and a second migration with the indexes behind them; a test checks with `EXPLAIN` on 110,000 rows that the list queries use the indexes. `PolicyViolation` now carries off-core's source position.
- **Server:** `gateway` (JWKS reader, key cache with 5-minute refresh and on-demand fetch for an unknown `kid` at most every 30 s, token verifier with ES256 and RS256 on the JDK), `config` (gateway and fetch settings), `http` (signed-in routes, problem catalogue in `problems/catalogue.json`, opaque cursors). `ova serve` starts the key cache when a gateway is configured; without one, signed-in endpoints answer `503 GATEWAY_NOT_CONFIGURED`.
- **OpenAPI:** every `/v1/` path, its parameters, bodies, problems and headers are in `openapi.yaml`; unit and E2E tests validate every answer against the served document.
- **E2E:** the test process generates the gateway keys, serves the JWKS on port 18443 of the CI runner and signs tokens; `deploy/compose.test.yml` points the OVA at it through `host-gateway`. The suite passed locally against the runnable JAR and an embedded PostgreSQL.
- **Deviations:** none from the plan. Log lines are plain text until PROJ-13, as the spec says.
