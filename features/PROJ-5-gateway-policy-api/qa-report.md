# QA Report: PROJ-5 Gateway Authentication and Policy Administration API (#12)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** `af40e2d` (feature code; this report is committed on top of it)

## Result
**Production-ready:** Yes
- Acceptance criteria: 40 of 40 passed (AC-38 locally; its CI run in the test environment is checked on the PR)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: all three settings turn the gateway on; one or two stop `ova serve` with exit code 2 and name the missing ones; a relative URL, another scheme or `http` for a host not on the allowlist exits with 2 (`GatewayConfigurationTest`, `ServeGatewayTest`).
- ✅ AC-2: without a gateway every signed-in endpoint answers `503 GATEWAY_NOT_CONFIGURED`; probes and `/openapi.json` unchanged (`SignedInApiTest`, `ServeGatewayTest`).
- ✅ AC-3: ES256 and RS256 tokens within the rules are accepted, `aud` as string or array, 60 s leeway on `exp`/`nbf`; header limit, forbidden members, `sub` and `org` rules checked.
- ✅ AC-4: `alg` `none`/`HS256`, `crit`, `jku`, wrong `aud`, expired, no `org`, `erased:` sub, bad signature, garbage, short RSA key: all the same `401 AUTHENTICATION_FAILED` with `WWW-Authenticate: Bearer`; the log names the check, never the token (captured log asserted).
- ✅ AC-5: array and space-separated string, exact matching (`ova:evaluate-x` holds none), other types hold no role.
- ✅ AC-6: the verifier reads only the listed claims; logs carry no claim values except `sub` (captured log asserted).
- ✅ AC-7: background fetch at start without waiting, refresh every 5 minutes, one extra fetch for an unknown `kid` at most every 30 s (`GatewayKeysTest` with an injected clock).
- ✅ AC-8 / EC-2: a failed fetch keeps the last copy until `OVA_GATEWAY_JWKS_MAX_AGE`; afterwards `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`, nothing stored; probes unaffected.
- ✅ AC-9 / EC-9: `https`/allowlisted `http`, every resolved address checked and the connection pinned to it, redirects and other statuses refused, 256 KiB and 5 s limits, extra CA file trusted (`FetcherTest`, `FetcherTlsTest`, `GatewayKeysTest`).
- ✅ AC-10: only public P-256 and RSA ≥ 2048 keys used; non-object, missing `keys` or private members refuse the whole JWKS; off-curve points refused.
- ✅ AC-11: `GET /v1/caller` with both, one or no role (unit and E2E, ES256 and RS256).
- ✅ AC-12: no role → `403 ROLE_MISSING` everywhere; `ova:evaluate` reads, lists and diffs, cannot publish or retire; `ova:policy-admin` alone does everything.
- ✅ AC-13: a digest of organisation B answers the same `404` as an unknown digest on every endpoint; lists show nothing of B.
- ✅ AC-14: `addedBy`/`retiredBy` only for policy administrators, in lists and by digest.
- ✅ AC-15 / EC-6: one entry per `id` in byte order, newest live version or none, version count with retired ones.
- ✅ AC-16 / EC-8: newest first by publication, `version` filter, unknown `id` gives an empty list; ids with `#`, `?`, `&` matched exactly when percent-encoded.
- ✅ AC-17: `limit` 1–1000 (default 100), opaque cursor, `next` only while more follow; every item exactly once while versions are published and retired between pages.
- ✅ AC-18: bad `limit`, malformed cursor, cursor of another list or query, missing `id` → `400` with `INVALID_LIMIT`, `INVALID_CURSOR`, `MISSING_PARAMETER`.
- ✅ AC-19 / AC-20 / AC-21: metadata, content byte for byte with matching SHA-256, `400 INVALID_DIGEST` for malformed and `404` for unknown digests.
- ✅ AC-22 / AC-23 / AC-24 / AC-25: `201` with `Location`, kind `published`, `addedBy`; same bytes again `200`; other bytes for the same version `409 VERSION_CONFLICT` with `storedDigest`; retired bytes `409 POLICY_VERSION_RETIRED`.
- ✅ AC-26: `422 POLICY_INVALID` with every violation, pointer, code and byte position for syntax errors; a fitness profile is refused; no content in the answer.
- ✅ AC-27 / AC-28: over 16 MiB with and without `Content-Length` → `413`; other content types → `415 UNSUPPORTED_MEDIA_TYPE`; nothing stored.
- ✅ AC-29 / AC-30: retiring returns the retired metadata, `alreadyRetired` false then true without a second record; foreign or unknown → `404`.
- ✅ AC-31 / AC-32 / AC-33 / EC-7: diff of stored versions and against a candidate with kinds, locations, values and default marks; identical candidate → no change in content; `422`, `413`, `415` for bad candidates; `404` on either side; missing or malformed `to` → `400`.
- ✅ AC-34: an unreachable store gives `503 STORE_UNAVAILABLE` with `Retry-After`; `/v1/caller` still works.
- ✅ AC-35: problem+json with type under the problems base ending in the kebab code, fixed title and detail; catalogue in resources and `openapi.yaml` list exactly the codes in use (`ProblemCatalogueTest`).
- ✅ AC-36: `Cache-Control: no-store` on every signed-in answer (asserted for every call in unit and E2E tests).
- ✅ AC-37: `openapi.yaml` describes every path, parameter, response and problem with the bearer scheme; every unit and E2E answer is validated against the served document.
- ✅ AC-38: `PolicyApiE2eTest` generates ES256 and RS256 keys at test time, serves the JWKS, covers caller with and without roles, publish, list, read, diff, retire and `401`, `403`, `404`, `409`, `413`, `422`. Passed locally against the runnable JAR with PostgreSQL; the image run happens in the PR's CI.
- ✅ AC-39: 110,000 versions in embedded PostgreSQL; `EXPLAIN` of every list page and lookup by digest shows index use and no sequential scan.
- ✅ AC-40: `docs/operations.md` section 6 lists every setting with its final name and default.

## Edge Cases
- ✅ EC-1: two concurrent publishers of the same version get one `201` and one `409`.
- ✅ EC-2: see AC-8.
- ✅ EC-3: a new `kid` is fetched once and accepted; a removed `kid` then gives `401`.
- ✅ EC-4: organisation claim of 256 characters or empty → `401`.
- ✅ EC-5: several spaces between roles → both roles.
- ✅ EC-6 to EC-9: see AC-15, AC-31, AC-16 and AC-9.

## Bugs
None found.

## Security
- Organisation isolation: every lookup is scoped by the token's organisation; foreign digests are indistinguishable from unknown ones.
- Tokens: no JOSE library at runtime, algorithms fixed per key, `alg`/`kid` from the header only select a key of the same type; `jku`/`jwk`/`x5u`/`x5c`/`crit` refused, so the token cannot point at its own keys.
- Fetching: SSRF controls of Section 13 (address check, pinned connection, no redirects, size and time limits).
- Logs: only the failed check, `sub`, and URLs without query; checked in tests. The local E2E run's server log showed only fetch outcomes and refused checks.
- No keys, certificates or tokens committed; all are generated at test time (gitleaks clean).

## Automated Tests
- Unit/integration: core 80, server 81 tests, all green; coverage gates met. `./mvnw -B spotless:check` green.
- E2E: 6 tests (`PolicyApiE2eTest` 4, `OpenApiDocumentE2eTest` 2) green locally against the JAR.

## Screenshots
None: the feature has no UI.
