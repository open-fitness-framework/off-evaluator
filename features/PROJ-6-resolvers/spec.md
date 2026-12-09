# PROJ-6: Resolvers and Retrieval Controls

**Status:** Planned
**Type:** Product
**Created:** 2026-12-09

## Dependencies
- PROJ-5 (gateway authentication and policy API): the one fetcher with the Section 13 controls (`OVA_FETCH_ALLOWED_HOSTS`, address checks, no redirects, `OVA_FETCH_CA_FILE`), used here for every network fetch
- PROJ-4 (trust policy store): the organisation's versions that are not retired, as the only source of the pinned trust policy
- PROJ-2 (CI and test environment)

## User Stories
- As the evaluation (PROJ-7) I want every artifact a request pins (profile, trust policy, reports) loaded and verified before off-core evaluates, so that evaluation stays free of network access and deterministic.
- As a caller I want to supply some artifacts myself and have the OVA find the rest in the OFC and in configured locations, so that I don't have to send what the catalogue already holds.
- As a caller I want to see, for every pinned artifact, where its bytes came from or why none could be found, so that I can tell missing evidence from a deleted or unreachable source.
- As an operator I want every fetch confined to configured destinations with size, time and parallelism limits, so that a crafted request cannot make the OVA call arbitrary hosts or exhaust an instance.
- As the CLI and the conformance adapter (PROJ-9) I want to evaluate from supplied files only, without a database or network.

## Out of Scope
- `POST /v1/evaluations`, how supplied files travel in a call, request body limits and the in-flight byte budget across evaluations (PROJ-7).
- The JSON shape of the resolution record inside the evaluation record (PROJ-7); this feature defines its content.
- Request building and the OFC's search endpoints (PROJ-11).
- The `ofc` health component (PROJ-3).
- Loading definitions from the OFC: definitions come from the supported set PROJ-7 ships; no `GET /v1/artifacts/resolve`, and no redirect is ever followed (the OFC's same-origin `308` exception of the briefing is dropped).
- Credentials for the OFC, mirrors or `id` locations: all reads are anonymous.
- Retries within one evaluation; caching negative answers; a persistent or shared cache.
- Retrieval of supporting evidence (extension E2).
- Forwarding `X-Request-Id` to the OFC (PROJ-13).

## Acceptance Criteria

### Configuration
- [ ] AC-1: Given `OVA_OFC_BASE_URL`, every entry of `OVA_FETCH_MIRRORS` and every entry of `OVA_FETCH_ID_PREFIXES` (each list comma-separated), then each must be an absolute URL ending in `/`, without user information, query or fragment, using `https`, or `http` only for a host on `OVA_FETCH_ALLOWED_HOSTS`; otherwise `ova serve` exits with code `2` and names the setting. A path prefix is allowed (e.g. `https://gateway.example/ofc/`).
- [ ] AC-2: Given `OVA_FETCH_TIMEOUT`, `OVA_FETCH_PARALLELISM`, `OVA_RESOLVE_DEADLINE` or `OVA_FETCH_CACHE_BYTES` with a malformed or non-positive value, then `ova serve` exits with code `2` and names the setting.
- [ ] AC-3: Given none of `OVA_OFC_BASE_URL`, `OVA_FETCH_MIRRORS` and `OVA_FETCH_ID_PREFIXES` is set, then artifacts are resolved from supplied files and the policy store only, and resolving makes no network connection.

### Order and sources
- [ ] AC-4: Given a pinned artifact, then the sources are asked in this fixed order, each only if configured and eligible: supplied files, policy store, OFC, mirrors in their configured order, `id` location. The first source that returns bytes with the pinned digest and within 16 MiB decides; later sources are not asked.
- [ ] AC-5: Given a supplied file whose SHA-256, computed by the OVA, equals a pinned artifact's digest, then that artifact is resolved from `supplied`, and no network source is asked for it.
- [ ] AC-6: Given a supplied file that matches no pinned artifact (or is larger than 16 MiB), then it is ignored and listed in the record as unused, with its digest and size.
- [ ] AC-7: Given the pinned `trustPolicy`, then it is looked up only among the caller organisation's versions in the policy store that are not retired; no other source is ever asked for it, even when a supplied file or the OFC holds bytes with its digest. A policy that is not there, retired or of another organisation is missing.
- [ ] AC-8: Given the pinned profile or a report, then the policy store is never asked for it.

### OFC
- [ ] AC-9: Given an artifact not resolved earlier and an OFC configured, then the OVA requests exactly `<OVA_OFC_BASE_URL>artifacts/sha256/<hex>` (the URL is built from the setting, never taken from an answer), whatever kind of artifact it is; `GET /v1/artifacts/resolve` is never called. An answer `200` whose bytes have the pinned digest resolves the artifact from `ofc`; its `Content-Type` is ignored.
- [ ] AC-10: Given the OFC answers `404`, then the OFC's answer is `not-found` and the next source is asked.
- [ ] AC-11: Given the OFC answers `410` with a problem body whose `deletedAt` is an RFC 3339 time and whose `reason` is a string of 1 to 64 printable characters, then the OFC's answer is `deleted` with these two values; with a missing or malformed body it is `deleted` without them. The next source is asked.
- [ ] AC-12: Given the OFC answers any other status (a redirect such as `308` included, which is not followed), times out, fails to connect, or the fetch is refused by the fetch controls, then the OFC's answer is `unavailable` with the cause (`status <n>`, `timeout`, `connection`, `refused`), and the next source is asked. Within one evaluation the OFC is asked at most once per artifact.

### Mirrors and `id` locations
- [ ] AC-13: Given `OVA_FETCH_MIRRORS`, then each mirror is asked in its configured order for `<mirror>artifacts/sha256/<hex>`, with the answers of AC-10 and AC-12; a `410` from a mirror is `not-found` (only the OFC's `410` carries deletion details).
- [ ] AC-14: Given an artifact whose `id` starts, compared as exact text, with an entry of `OVA_FETCH_ID_PREFIXES`, then after the mirrors the OVA fetches that `id` without its fragment (a query string is kept), with the answers of AC-13.
- [ ] AC-15: Given an artifact whose `id` starts with no configured prefix (e.g. `https://a.example.evil/r.jwt` with the prefix `https://a.example/`), then its `id` is never contacted and the `id` location is not listed as asked.

### Wrong bytes and fetch controls
- [ ] AC-16: Given a network source answers `200` with bytes of another digest, then its answer is `other-bytes` and the next source is asked; given a body larger than 16 MiB, then the OVA stops reading at the limit, the answer is `too-large`, and the next source is asked.
- [ ] AC-17: Given any network fetch, then it goes through PROJ-5's fetcher with all its controls (scheme, allowlist, address checks, connection to the checked address, no redirects, `OVA_FETCH_CA_FILE`); e.g. an OFC host that resolves to a private address and is not on `OVA_FETCH_ALLOWED_HOSTS` gives `unavailable (refused)`.

### Resolution record
- [ ] AC-18: Given a resolution, then the record has one entry per pinned artifact in request order (profile, trust policy, then reports), each with its role (`profile`, `trustPolicy`, `report`), `id`, digest and outcome: `resolved` with the source and whether the bytes came from the cache, or `missing`.
- [ ] AC-19: Given an entry, then it lists every source that was asked, in order, with its answer: `not-found`, `deleted` (OFC only, with `deletedAt` and `reason` when well-formed), `other-bytes`, `too-large`, or `unavailable` with its cause. Sources that were not configured, not eligible or not reached are not listed.
- [ ] AC-20: Given the record, then sources are named `supplied`, `policy-store`, `ofc`, `mirror-1`, `mirror-2`, … and `id-location`; it contains no base URL, query string, artifact bytes, content or token.

### Limits
- [ ] AC-21: Given a network fetch, then it must connect within 5 seconds and finish within `OVA_FETCH_TIMEOUT` (default 30 seconds); otherwise the answer is `unavailable (timeout)` and the next source is asked.
- [ ] AC-22: Given one evaluation, then at most 16 fetches run at the same time; given several evaluations on one instance, then at most `OVA_FETCH_PARALLELISM` (default 64) fetches run at the same time in all.
- [ ] AC-23: Given the artifacts resolved for one evaluation, from every source (supplied files, policy store, cache and network), exceed 256 MiB in all (off-core's total), then the resolution ends with `RESOURCE_LIMIT`, and no partial set of artifacts is handed on.
- [ ] AC-24: Given the resolution of one evaluation takes longer than `OVA_RESOLVE_DEADLINE` (default 2 minutes), then its open fetches are cancelled, the resolution ends with `RESOURCE_LIMIT`, and no partial set of artifacts is handed on.
- [ ] AC-25: Given 1,000 reports of 10 KiB each, served by the stub OFC with 50 ms delay per answer, then their resolution finishes in under 10 seconds.

### Cache
- [ ] AC-26: Given an artifact of at most 4 MiB was resolved from a network source, then a later resolution, for any organisation, takes it from the cache without asking any source; the record says it came from the cache and names the source it was fetched from.
- [ ] AC-27: Given an artifact larger than 4 MiB, or a negative answer (`not-found`, `deleted`, `other-bytes`, `too-large`, `unavailable`), then it is not cached, and a later resolution asks the sources again.
- [ ] AC-28: Given the cache, then its content never exceeds `OVA_FETCH_CACHE_BYTES` (default 64 MiB), and the least recently used artifacts are evicted first.
- [ ] AC-29: Given supplied files and policies from the store, then they never enter the cache.

### Separation from evaluation
- [ ] AC-30: Given a resolution has finished, then off-core receives only verified bytes through a source without network access; no network request is made while off-core evaluates.
- [ ] AC-31: Given any network fetch, then it is logged with the source name, scheme, host, path, answer and duration; never with a query string, bytes or a token.
- [ ] AC-32: Given `docs/operations.md`, then it lists the final names, formats and defaults of every setting this feature reads.

## Edge Cases
- EC-1: The same digest is pinned by several report entries → it is fetched once; each entry shows the same outcome.
- EC-2: The profile's bytes are supplied and also held by the OFC → resolved from `supplied`; the OFC is not asked.
- EC-3: The OFC is down → every OFC answer is `unavailable (connection)`; mirrors and `id` locations are still asked; what a missing report means for the decision is off-core's rule (`REPORT_UNAVAILABLE`, PROJ-7).
- EC-4: The OFC answers `410` and a mirror holds the bytes → resolved from the mirror; the entry still shows the OFC's `deleted` answer.
- EC-5: A mirror and an `id` location both hold the bytes → resolved from the mirror, which comes first.
- EC-6: `reportResources` is empty → only the profile and the trust policy are resolved.
- EC-7: A fetch returns correct bytes after the resolution deadline → ignored; the resolution ends with `RESOURCE_LIMIT` (AC-24).
- EC-8: An `id` with a fragment (`…/r.jwt#x`) under a configured prefix → fetched without `#x`.
- EC-9: A cached artifact first fetched for organisation A is used for organisation B → allowed; cached bytes are public artifacts verified by digest.

## Technical Requirements
- The sources and the resolution live in the `resolve` package of `off-evaluator-core`; every network access goes through the `fetch` package (PROJ-5), the only package that uses `java.net` (ArchUnit). The core knows no HTTP server.
- One entry point for later features: given the organisation (optional), the supplied files and the pinned refs, it returns the verified bytes per ref and the resolution record, or `RESOURCE_LIMIT`. PROJ-7 uses all sources; PROJ-9's `ova evaluate` and the conformance adapter use supplied files only, with no database and no network; PROJ-11 uses it for the reports it found.
- New settings: `OVA_FETCH_MIRRORS`, `OVA_FETCH_ID_PREFIXES`, `OVA_FETCH_TIMEOUT` (an ISO 8601 duration or whole seconds, as `OVA_GATEWAY_JWKS_MAX_AGE`; default `PT30S`), `OVA_FETCH_PARALLELISM` (default 64), `OVA_RESOLVE_DEADLINE` (the same format; default `PT2M`), `OVA_FETCH_CACHE_BYTES` (default 67108864); `OVA_OFC_BASE_URL` as in AC-1.
- Tests use an in-process stub OFC, stub mirrors and a stub `id` location; no test needs the real network. The clock is injected, so that timeouts and the deadline are tested without waiting.
- Until PROJ-13, log lines are plain text, with the content rules of AC-31.

## Open Questions
- [ ] Whether the OVA reaches the OFC inside the combined deployment or through the gateway (where anonymous reads are rate-limited) is decided with the combined deployment; a request with thousands of reports may need the direct route.

## Product Decisions
- Scope: the OVA's loading of every pinned artifact before off-core evaluates, from supplied files, the policy store, the OFC, mirrors and `id` locations, with a bounded cache and a resolution record; no HTTP endpoint of its own, because a "resolve this for me" endpoint would let callers make the OVA fetch on demand (2026-12-09).
- OFC by digest only (`artifacts/sha256/<hex>`), for every kind of artifact: definitions come from the supported set at start, so nothing is looked up by id during an evaluation. No `resolve`, no redirects at all; the briefing's same-origin `308` exception is dropped. No token, no retries within one evaluation; `404`, `410` and failures are recorded and the next source is asked, also after a `410` (2026-12-09).
- Configured HTTPS locations are of two kinds: mirrors with the OFC's layout, asked by digest (`OVA_FETCH_MIRRORS`), and `id` locations, fetched at the artifact's own URL under a configured prefix (`OVA_FETCH_ID_PREFIXES`). Nothing outside these is ever fetched (Section 13 destination control); prefixes end in `/` and are compared as exact text (2026-12-09).
- Fixed order: supplied, store, OFC, mirrors, `id` location. The trust policy comes from the store only, so that no request, report or catalogue content can supply a policy and no policy is fetched over the network. Wrong or oversized bytes fall through to the next source, so that one misbehaving source cannot hide an artifact another holds (2026-12-09).
- Resolution record: one entry per pinned artifact with every source asked and its answer; sources named, not addressed, because base URLs may be internal host names of the deployment; unused supplied files listed (2026-12-09).
- Limits: 5 s connect, 30 s per fetch, 16 parallel fetches per evaluation and 64 per instance, 256 MiB and 2 minutes per evaluation; exceeding the total or the deadline is `RESOURCE_LIMIT`, never a partial set (Section 10.1). Cache: 64 MiB in memory, artifacts up to 4 MiB, positive answers only, shared across organisations because the bytes are public and verified by digest (2026-12-09).
