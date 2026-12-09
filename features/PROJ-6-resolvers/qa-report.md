# QA Report: PROJ-6 Resolvers and Retrieval Controls (#16)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** `09dc9d8`

## Result
**Production-ready:** Yes
- Acceptance criteria: 32 of 32 passed (AC-32 checked by reading `docs/operations.md`)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

The feature has no HTTP endpoint and no UI (PROJ-7 calls it), so every criterion is tested in-process against a stub OFC, stub mirrors and a stub `id` location (`ResolverTest` and the tests named below), and the settings through `ova serve`.

## Acceptance Criteria
- ✅ AC-1: valid bases (path prefix, allowlisted `http`) accepted; relative, `ftp`, `http` for a host not on the allowlist, user information, query, empty query, fragment, missing trailing `/`, empty list entries refused; `ova serve` exits `2` and names the setting (`FetchLocationTest`, `ResolveConfigurationTest`, `ServeGatewayTest`).
- ✅ AC-2: `0`, `-1`, `soon`, `1.5`, overflowing numbers and `PT0S` refused for all four limits; exit `2` with the name.
- ✅ AC-3: without the three URL settings no fetcher exists at all; supplied files and the store resolve, reports not supplied are `missing`.
- ✅ AC-4: fixed order supplied, store, cache, OFC, mirrors in order, `id` location; first match wins, later sources get no request.
- ✅ AC-5: a supplied file with the pinned digest resolves as `supplied`; the OFC receives no request.
- ✅ AC-6: unmatched and oversized (16 MiB + 1) files listed as unused with digest and size; an oversized file with a pinned digest is `supplied: too-large`.
- ✅ AC-7: the trust policy is only asked from the store (organisation's versions that are not retired; checked against embedded PostgreSQL with a retired version, another organisation and no organisation); a supplied copy and an OFC copy are never used.
- ✅ AC-8: the store is called once per resolution, only for the trust policy.
- ✅ AC-9: exactly `<base>artifacts/sha256/<hex>` with a path prefix; `Content-Type: text/html` is ignored.
- ✅ AC-10: `404` → `not-found`, next source asked.
- ✅ AC-11: `410` with valid `deletedAt`/`reason` → `deleted` with both; missing, malformed, too long or control characters → `deleted` without them; next source asked.
- ✅ AC-12: `503` → `status 503`, `308` → `status 308` without following `Location`, `203` → `status 203`, closed port → `connection`, private address not allowlisted → `refused`, slow answer → `timeout`; one OFC request per artifact.
- ✅ AC-13: mirrors asked in order by digest; a mirror's `410` is `not-found`.
- ✅ AC-14: `id` under a prefix fetched after the mirrors, without fragment, query kept.
- ✅ AC-15: `http://ids.test.evil:<port>/…` with prefix `http://ids.test:<port>/` gets no request and no `id-location` entry.
- ✅ AC-16: wrong bytes → `other-bytes`, 16 MiB + 1 → `too-large`, next source resolves.
- ✅ AC-17: every network read goes through the PROJ-5 fetcher (ArchUnit: `java.net` only in `fetch`); refused address shown above.
- ✅ AC-18: one entry per pinned artifact in order profile, trust policy, reports, with role, `id`, digest and outcome (source, from cache).
- ✅ AC-19: asked sources listed in order with their answers; sources not configured, not eligible or not reached are absent.
- ✅ AC-20: record entries contain only source names; no host, URL or `/`.
- ✅ AC-21: 5 s connect limit and `OVA_FETCH_TIMEOUT` per fetch; a short timeout against a slow stub gives `unavailable (timeout)`.
- ✅ AC-22: 64 reports at 30 ms: at most 16 requests in flight; four evaluations with parallelism 3: at most 3 in flight.
- ✅ AC-23: over the total → `RESOURCE_LIMIT` (`TOTAL_BYTES`), no artifacts; the limit equals off-core's 256 MiB.
- ✅ AC-24: moving the injected clock past the deadline ends the resolution within one poll interval with `RESOURCE_LIMIT` (`DEADLINE`); open fetches are interrupted.
- ✅ AC-25: 1,000 reports of 10 KiB at 50 ms each resolve in about 3.5 s (limit 10 s).
- ✅ AC-26: a second resolution for another organisation takes the artifact from the cache with no request; record says `ofc`, from cache.
- ✅ AC-27: a 4 MiB + 1 artifact and a `404` are asked again the next time.
- ✅ AC-28: the cache never exceeds its size; the least recently used entries are evicted first (`ArtifactCacheTest`).
- ✅ AC-29: a supplied profile resolved earlier is fetched from the OFC on the next resolution without it.
- ✅ AC-30: off-core reads the verified bytes through an in-memory resolver (`VerifiedResolution` verifies them); it has no network access.
- ✅ AC-31: log lines `fetch source=… scheme=… host=… path=… answer=… durationMs=…`; an `id` with `?token=abc` and the artifact content never appear (`ResolverLogTest`).
- ✅ AC-32: `docs/operations.md` section 6 lists all seven settings with format, default and effect.

## Edge Cases
- ✅ EC-1: the same report pinned twice: one request, both entries equal.
- ✅ EC-2: supplied profile also on the OFC: `supplied`, the OFC is not asked.
- ✅ EC-3: OFC down: `unavailable (connection)`, the mirror still resolves.
- ✅ EC-4: OFC `410` and a mirror holds the bytes: resolved from `mirror-1`, the entry shows `deleted`.
- ✅ EC-5: mirror and `id` location both hold the bytes: `mirror-2` wins, the `id` location gets no request.
- ✅ EC-6: no reports: only profile and trust policy entries.
- ✅ EC-7: bytes arriving after the deadline are ignored; `RESOURCE_LIMIT`.
- ✅ EC-8: `…/r.jwt?v=1#x` fetched as `/r.jwt?v=1`.
- ✅ EC-9: cache reused for another organisation.

## Bugs
None found.

## Security
- **Destination control:** URLs are only built from configured bases (`artifacts/sha256/<hex>`, hex checked) or from an `id` that starts with a configured prefix as exact text; because every prefix ends in `/` after its authority, the host and port cannot change (`a.example.evil`, `A.example`, `http` vs `https` and other ports do not match). Nothing is taken from an answer; redirects are not followed.
- **Policies:** the trust policy comes only from the caller organisation's versions that are not retired; supplied files, cache and network are never eligible for it. A store outage raises an error instead of a silent `missing`.
- **Resource exhaustion:** 16 MiB per body (reading stops), 4 KiB error bodies, 16 fetches per evaluation, instance-wide permits, 256 MiB total and the deadline; the cache is bounded.
- **Logs and record:** no query strings, bytes, tokens or base URLs in the record or the log lines; configuration errors never repeat the URL.
- Tests generate no key material; stub servers use plain `http` on allowlisted test host names.

## Automated Tests
- `./mvnw -B spotless:check` and `./mvnw -B verify` green: core 136 tests, server 86 tests; JaCoCo gates met (core ≥ 90 % lines, ≥ 85 % branches); Error Prone + NullAway clean; ArchUnit green.
- New: `ResolverTest` (35), `ResolverLogTest`, `ResolveModelTest`, `ArtifactCacheTest`, `FetchLocationTest`, `FetchLimitsTest`, `StoreTrustPoliciesIntegrationTest`, `ResolveConfigurationTest`, new cases in `ServeGatewayTest`. Timing tests run three times in a row without failures.
- E2E: no change; no endpoint uses the resolver yet (PROJ-7).

## Screenshots
None: no UI and no new endpoint.
