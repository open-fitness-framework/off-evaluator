# Design: PROJ-6 Resolvers and Retrieval Controls

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- fetch                        PROJ-5's one Section 13 fetcher (the only package that uses java.net), extended:
|   +-- Fetch limits             body limit (16 MiB here, 256 KiB for the JWKS), connect time (5 s),
|   |                            time per fetch (OVA_FETCH_TIMEOUT), short error body (for the OFC's 410)
|   +-- Fetch location           a checked URL (absolute, https or allowlisted http, no user info);
|   |                            gives scheme, host and path for the log, never the query string;
|   |                            "base + artifacts/sha256/<hex>" and "id without fragment" are built here
|   +-- Fetcher                  unchanged controls: address check, connection to the checked address,
|                                no redirects; stops reading at the body limit; can be cancelled
+-- resolve                      new
    +-- Resolver settings        OFC base, mirrors, id prefixes, timeout, parallelism, deadline, cache size
    +-- Pinned artifacts         profile, trust policy, reports (in request order)
    +-- Trust policy source      "the organisation's versions that are not retired" (policy store adapter)
    +-- Artifact cache           in memory, by digest, at most OVA_FETCH_CACHE_BYTES, least recently used
    |                            evicted first, only network artifacts up to 4 MiB
    +-- Resolver                 the one entry point: organisation (optional), supplied files, pinned refs
    |   +-- supplied             matched by SHA-256 the OVA computes; never for the trust policy
    |   +-- policy-store         only for the trust policy
    |   +-- cache                after supplied and store, before any network source
    |   +-- ofc                  <base>artifacts/sha256/<hex>; 404 not-found, 410 deleted (+deletedAt, reason)
    |   +-- mirror-1 … mirror-n  same address scheme; their 410 is not-found
    |   +-- id-location          the id without fragment, only under a configured prefix (exact text)
    |   +-- limits               16 fetches per evaluation, OVA_FETCH_PARALLELISM per instance,
    |                            256 MiB per evaluation, OVA_RESOLVE_DEADLINE
    +-- Resolution record        one entry per pinned artifact; every source asked with its answer;
    |                            outcome resolved (source, from cache) or missing; unused supplied files
    +-- Resolved artifacts       verified bytes only, handed to off-core as an in-memory resolver
                                 (no network while off-core evaluates)

off-evaluator-server
+-- config
|   +-- Resolve configuration    reads and checks the seven OVA_* settings; a bad value stops
|                                `ova serve` with exit code 2 and names the setting
+-- cli/serve                    builds the resolver at start (used by PROJ-7)
```

## B) Data Model
Nothing is stored in the database. In memory only:

- **Cache entry:** the digest and the verified bytes (at most 4 MiB), the source it was fetched from (`ofc`, `mirror-n`, `id-location`). The whole cache holds at most `OVA_FETCH_CACHE_BYTES` (default 64 MiB). Shared by all organisations: the bytes are public artifacts verified by digest. Lost on restart.
- **Resolution record** (returned to the caller, PROJ-7 puts it in the evaluation record):
  - per pinned artifact: role (`profile`, `trustPolicy`, `report`), `id`, digest; the list of sources asked with their answer (`not-found`, `deleted` with `deletedAt` and `reason` when well-formed, `other-bytes`, `too-large`, `unavailable` with `status <n>`, `timeout`, `connection` or `refused`); outcome `resolved` with source and "from cache", or `missing`;
  - unused supplied files: digest and size.
  - Sources appear by name only, never with an address, query string, bytes or token.
- **Resolved artifacts:** per pinned artifact the verified bytes, or nothing if missing. Either the full set and record, or `RESOURCE_LIMIT` (total over 256 MiB or deadline passed) with no artifacts at all.

## C) Technical Decisions
- **Extend the one fetcher instead of a second one:** every network read keeps the same Section 13 controls (allowlist, address check, connection to the checked address, no redirects, extra CA file). The fetcher gets configurable limits: 16 MiB and `OVA_FETCH_TIMEOUT` for artifacts, a separate 5 s connect limit, and it may read a short error body (up to 4 KiB) so the OFC's `410` details can be read. The gateway JWKS keeps its 256 KiB and 5 s.
- **URLs stay inside the fetch package:** the architecture test allows `java.net` only there, so the resolver works with "fetch locations" that the fetch package checks and builds. That also makes it impossible to fetch a URL taken from an answer: the only ways to build one are "base + `artifacts/sha256/<hex>`" and "the pinned id, without fragment, under a configured prefix".
- **Fixed order per artifact, artifacts in parallel:** each distinct pinned artifact walks the sources one after another (first match wins); different artifacts are resolved side by side on virtual threads. A per-evaluation limit (16) and an instance-wide limit (`OVA_FETCH_PARALLELISM`) are counted per fetch, so a request with 1,000 reports does not block other evaluations completely and still finishes quickly (1,000 × 50 ms ÷ 16 ≈ 3 s).
- **Same artifact pinned twice is resolved once:** identical refs (same id and digest) share one walk; each entry in the record shows the same outcome (EC-1).
- **Supplied files by digest:** the OVA computes SHA-256 of every supplied file; a file over 16 MiB is never used and is listed as unused (and, if its digest is pinned, the supplied answer is `too-large`). `supplied` is listed as asked only when files were supplied at all.
- **Trust policy only from the store:** the trust policy entry asks only the trust policy source; supplied files, cache and network are never eligible. A policy of another organisation, a retired version or no organisation at all gives `missing`. The source is an interface with the policy store as the server's implementation, so the CLI (PROJ-9) can plug in its policy files without a database.
- **Cache between store and network:** a cache hit asks no network source; the record says `resolved`, the original source, and "from cache". Only network bytes up to 4 MiB enter it; negative answers, supplied files and store policies never do. A cached artifact is served even if the OFC has deleted it since (the bytes are verified by digest).
- **Limits end the whole resolution:** the running total of resolved bytes is checked as each artifact resolves; over 256 MiB, or past the deadline, all open fetches are cancelled and the result is `RESOURCE_LIMIT` with nothing handed on. Bytes arriving after the deadline are ignored.
- **Injected clock for the deadline:** the resolver checks the deadline against an injected clock at short intervals, so tests move the clock forward instead of waiting. Per-fetch timeouts are socket timeouts; tests for them use short configured limits against slow stubs.
- **Policy store failure:** if the database cannot be reached while looking up the trust policy, the resolution fails with the store's existing "unavailable" error (PROJ-7 maps it to `503`, as the policy API does), not with a `missing` policy, so a database outage is never mistaken for a missing policy.
- **Logging:** one plain-text line per network fetch (until PROJ-13): source name, scheme, host, path, answer and duration in milliseconds. Never the query string, bytes or tokens.
- **Tests:** in-process stub OFC, mirrors and `id` location (the JDK's built-in HTTP server in test scope) on host names that the test resolver points at 127.0.0.1 and that are on the allowlist; TLS tests, if any, use certificates generated at test time.

## D) Dependencies
- `org.slf4j:slf4j-api` in `off-evaluator-core` (already managed in the parent POM and used by the server) for the fetch log lines. No other new packages.

## E) Backend Needed?
Yes, but no new endpoint: this is core logic that PROJ-7 (`POST /v1/evaluations`), PROJ-9 (CLI, supplied files only) and PROJ-11 call. `ova serve` reads and checks the new settings at start.

## F) Operations
- **New dependencies → health check:** none new. The OFC already has the `ofc` component planned in PROJ-3; mirrors and `id` locations stay without a health component (`docs/operations.md`, section 4).
- **New state → `state`:** none; the cache is in memory.
- **New secrets (names only):** none; all reads are anonymous.
- **Settings:** `OVA_OFC_BASE_URL`, `OVA_FETCH_MIRRORS`, `OVA_FETCH_ID_PREFIXES`, `OVA_FETCH_TIMEOUT` (`PT30S`), `OVA_FETCH_PARALLELISM` (64), `OVA_RESOLVE_DEADLINE` (`PT2M`), `OVA_FETCH_CACHE_BYTES` (67108864) with their final formats in `docs/operations.md`, section 6 (AC-32).
- **Feature flag:** none.

## Decision Log
- **Decision:** extend PROJ-5's fetcher with configurable limits and a short error body | **Alternative:** a second HTTP client for artifacts | **Trade-off:** one place for all Section 13 controls; the fetcher's constructor grows (2026-12-09)
- **Decision:** cache consulted after supplied files and the store, before the OFC | **Alternative:** cache first | **Trade-off:** supplied bytes always win and are recorded as `supplied`; a cache hit costs one map lookup more (2026-12-09)
- **Decision:** deduplicate by exact ref (id and digest) | **Alternative:** by digest alone | **Trade-off:** the same digest under two different ids may be fetched twice, but each entry's `id-location` is that entry's own id (2026-12-09)
- **Decision:** policy store outage fails the resolution instead of recording `missing` | **Alternative:** record `unavailable` for the store | **Trade-off:** callers get a retryable error instead of a decision that blames a missing policy (2026-12-09)
- **Decision:** trust policy source as an interface | **Alternative:** the resolver takes the policy store directly | **Trade-off:** the CLI can evaluate without a database (PROJ-9) (2026-12-09)

## Implementation
- **fetch:** `FetchLimits` (body limit, connect time, time per fetch, error body size) and a new `Fetcher` constructor; the JWKS path keeps its 256 KiB / 5 s through the old constructors. `FetchResult.Failed` carries the start of an error body (at most 4 KiB for artifacts, used for the OFC's `410`). `FetchLocation` is the checked URL: `base(…)` validates a configured base (AC-1), `artifact(hex)` builds `<base>artifacts/sha256/<hex>`, `under(id)` gives the `id` without fragment if it starts with the prefix as exact text; its `toString()` and `path()` never include the query string.
- **resolve:** `Resolver.resolve(organisation, suppliedFiles, PinnedArtifacts)` returns `ResolveResult.Completed` (the `ResolutionRecord` and `ResolvedArtifacts`, whose `resolver()` is an off-core in-memory resolver over verified bytes) or `ResolveResult.ResourceLimit` (`TOTAL_BYTES` or `DEADLINE`). `TrustPolicySource` with `StoreTrustPolicies` (policy store, not retired, own organisation). `ArtifactCache` is an LRU by digest. One log line per network fetch via SLF4J (`fetch source=… scheme=… host=… path=… answer=… durationMs=…`).
- **server:** `ResolveConfiguration` reads the seven settings; `ova serve` builds the resolver at start (PROJ-7 will use it). The duration format is shared with `OVA_GATEWAY_JWKS_MAX_AGE`.
- **Deviations:** an `id` that starts with a prefix but is not a valid URL is recorded as `id-location: unavailable (refused)`. An empty entry in a URL list (e.g. a trailing comma) stops the start. The deadline is checked against the injected clock every 20 ms; per-fetch timeouts are socket timeouts, tested with short limits. A store outage propagates as the store's exception instead of a `missing` policy (Decision Log).
- **Tests:** stub OFC, mirrors and `id` location on the JDK's built-in HTTP server (test scope) under allowlisted test host names that resolve to 127.0.0.1; no TLS material is committed.
