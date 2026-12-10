# Design: PROJ-13 Application observability

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP, still deterministic)
+-- observe                        new
|   +-- Request id rule            1 to 128 characters from [A-Za-z0-9._-]; used by the server to take
|   |                              over or generate an id and by the fetcher before it sends one
|   +-- Log context                carries the request id into the worker threads of a resolution and
|   |                              of a draft, so that their log lines have it as well
|   +-- Core metrics (interface)   what the core reports: artifact resolutions and fetch durations,
|                                  draft fetches, budget admissions, store query durations; a "none"
|                                  implementation for the CLI, the adapter and the tests
+-- fetch/Fetcher                  can send X-Request-Id (only when the caller passes one)
+-- resolve/Resolver               passes the request id only to OFC fetches; artifact fetch events at
|                                  DEBUG (artifact, 404, 410) or WARN (everything else); reports each
|                                  source's answer and each fetch's duration; tells its cache size
+-- policy/PolicyDrafts            passes the request id only to the OFC issuer-directory lookups;
|                                  draft fetch events stay at INFO; reports each draft fetch
+-- evaluate/ByteBudget            reports per lease whether it was admitted at once, waited or refused
+-- db/PolicyRepository            times every query under a fixed query name

off-evaluator-server
+-- logging                        new
|   +-- JSON line encoder          one JSON object per line: ts (UTC, ms), level, event, requestId,
|   |                              then the event's own fields with their JSON types; library lines
|   |                              become library.log with logger and message; exceptions become
|   |                              error + stackTrace (class, method, line per frame) + causes
|   |                              (classes only), never a message; a URL value keeps scheme, host,
|   |                              port and path only
|   +-- Library filter             drops library lines below WARN before they are built
|   +-- Log settings               OVA_LOG_LEVEL (ERROR, WARN, INFO, DEBUG; default INFO)
|   +-- logback.xml                asynchronous, never blocking console appender (stdout for serve,
|                                  stderr for every other command)
+-- resources/logging/events.json  the event catalogue: every event with its level(s) and fields
+-- http/Request observation       before every request: take over or generate the request id, put it
|                                  into the log context and the response header; after it: the
|                                  http.request event (INFO for signed-in routes, DEBUG for the rest)
|                                  and the HTTP metrics, by route template ("unmatched" for no route)
+-- metrics                        new
|   +-- OVA metrics                every ova_* series of AC-18 on its own Prometheus registry, plus
|   |                              the JVM and process metrics; implements the core metrics interface
|   +-- Management server          the JDK's HTTP server on OVA_METRICS_PORT, only GET /metrics
|   +-- Metrics settings           OVA_METRICS_ENABLED (default false), OVA_METRICS_PORT (default 9464)
+-- cli                            serve: start, start failure and warnings as events; binds the
                                   management port before the API starts; migrate and pseudonymise:
                                   results on stdout, events on stderr; evaluate and policy unchanged

deploy/compose.test.yml            ova with metrics on (9464 published); a second instance ova-idle
                                   (8081, 9465) that only the probes reach, for the idle memory test
off-evaluator-e2e                  JSON line check on the OVA's container log, ova_build_info, idle RSS
```

## B) Data Model
Nothing is stored. New in memory only: the Prometheus registry (a few hundred series, bounded by fixed
label sets) and the request id per request.

The event catalogue (`off-evaluator-server/src/main/resources/logging/events.json`) lists for each
event its name, its allowed level(s), a one-line description and its fields with their JSON type.
The fields `ts`, `level`, `event` and `requestId` are common to every event.

## C) Technical Decisions
- **Own JSON encoder on Logback, events with SLF4J's fluent API** (event name as message, fields as
  key-value pairs): fixed by `docs/stack.md`; gives typed members (AC-1, AC-12) and one place that
  decides what an exception or a URL looks like (AC-7, AC-15).
- **Exceptions as class + frames + cause classes, never messages:** the encoder never calls
  `getMessage()`, for our own events and library lines alike (AC-5, AC-7, Product Decision).
- **The catalogue is enforced at test time in two ways** (AC-14): (1) a test-only appender checks every
  event any server test logs against the catalogue (event listed, level allowed, every field named),
  and a JUnit extension fails the test that logged it; (2) a source check finds every event name in the
  main sources of core and server and requires it in the catalogue. A third test checks that no field
  name in the catalogue is a sensitive one and that `sub` appears only in `policy.change` (AC-15).
- **Request id** (AC-8, AC-9): set by a before-handler for every request (probes, 404 included) and
  returned in `X-Request-Id`; it travels as a plain value through evaluation, resolver and drafts to
  the one fetcher, which sends it only when the resolver or the draft passes it, i.e. for the OFC.
  The core puts it into the log context of its worker threads, so their lines carry `requestId` too.
- **Route template, not path** (AC-10, EC-3): taken from Javalin's matched endpoint; a request no route
  matches uses the fixed value `unmatched` and logs at DEBUG.
- **Logging never holds a request** (EC-2): an asynchronous appender that drops lines instead of
  waiting when its queue is full; the queue is flushed when a command ends.
- **Library lines filtered early:** a turbo filter drops library events below WARN before Jetty or
  Hikari format them, so `OVA_LOG_LEVEL=DEBUG` shows the OVA's own debug events only (AC-5).
- **Metrics through an interface in the core** (AC-18, Accepted cost drivers): the core never sees
  Prometheus; it reports fixed names (source, result, query name) to an interface the server
  implements. Gauges (budget, cache, pool, JWKS age, definitions) are read when scraped.
- **Management server on the JDK's HTTP server** (AC-16, stack): bound before the API port, so a busy
  port stops the start like a busy API port (AC-17); never created with metrics off.
- **Label values only from fixed sets** (AC-19, EC-8): route templates, methods, status numbers,
  problem and error codes (enum names, so a new code is a new value, never an error), decision values,
  sources, results, actions, states and query names. No organisation, `sub`, id, digest, URL or host.
- **Idle memory measured on a second OVA instance** (AC-22): `ova-idle` in the test compose file gets
  only the probes; the E2E test waits 10 s after its `/readyz` answers 200 and reads
  `process_resident_memory_bytes`.

## D) Dependencies
- `io.prometheus:prometheus-metrics-core`, `prometheus-metrics-exposition-textformats`,
  `prometheus-metrics-instrumentation-jvm` (already in the parent's BOM; fixed by `docs/stack.md`):
  the metrics, the text format and the JVM/process metrics (AC-16, AC-18).
- No other new packages; the JDK's `com.sun.net.httpserver` serves `/metrics`.

## E) Backend Needed?
Yes: it is the OVA's own server; no new service or storage.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none.
- **New secrets (names only):** none.
- **Feature flag:** none (metrics are off by default through `OVA_METRICS_ENABLED`).
- **Changed limits:** none. `deploy/compose.test.yml` turns metrics on for `ova`, publishes `9464`,
  and adds `ova-idle` (also `mem_limit: 1g`) on `8081` and `9465`.
- **`docs/operations.md`:** settings `OVA_LOG_LEVEL`, `OVA_METRICS_ENABLED`, `OVA_METRICS_PORT`; the
  metric list with labels; the pointer to the catalogue; request id forwarded to the OFC only; the
  management port never through the gateway (AC-23).

## G) Cost drivers
- **AC-18 to AC-20, the full metric list:** about 20 instrumentation points in core and server, through
  one interface · listed in the spec.
- **AC-9, request id to the OFC:** one extra parameter through evaluation, resolver, drafts and the
  fetcher · listed in the spec.
- **AC-22, idle RSS test:** a second OVA container in the test compose file · listed in the spec.
- **AC-14, catalogue enforced:** a test appender, a JUnit extension and a source check · **not listed**;
  cheaper variant: only the source check of event names, without checking fields at run time.

## H) Consequences
At the load from the spec (two lines per signed-in call at INFO, a scrape every 15–60 s):
- **Memory:** a few MB for the registry and the JVM collectors, one thread for the management server;
  expected idle RSS well below 256 MiB (limit: 1 GB container, 256 MiB idle, PRD).
- **Response time:** unchanged within measurement noise; logging is asynchronous, metrics are counters.
- **Storage growth:** none in the OVA; log volume falls (per-fetch lines move to DEBUG).
- **Running cost:** none.

## Decision Log
- **Decision:** the catalogue is checked at run time in the server tests plus a source check |
  **Simpler alternative:** only grep event names in the sources | **Why not enough:** AC-14 also needs
  unknown fields to fail a test, and fields are added in code paths a grep cannot tie to an event.
  (2026-12-10)
- **Decision:** the request id reaches the core as a plain parameter and is put into the log context
  only in the core's own worker threads | **Simpler alternative:** let the fetcher read the log context
  | **Why not enough:** the fetcher would then decide what to forward; AC-9 needs only OFC fetches to
  send it, which only the resolver and the draft know. (2026-12-10)
- **Decision:** `ova-idle` as a second instance for AC-22 | **Simpler alternative:** measure the main
  `ova` first in the E2E run | **Why not enough:** test order is not fixed and other suites call the
  OVA before; the spec requires an instance that received only probes. (2026-12-10)
- **Decision:** unmatched paths log `http.request` at DEBUG with route `unmatched` | **Simpler
  alternative:** INFO like signed-in routes | **Why not enough:** scanners would fill the log at INFO;
  the spec lists INFO only for signed-in routes. (2026-12-10)
- **Decision:** `ova_evaluations_total` counts decisions only (status = the decision's
  `evaluationStatus`, result = its result or `none`); refusals and cancellations are counted in the
  HTTP metrics by status and problem code | **Simpler alternative:** count refusals with status
  `refused` | **Why not enough:** mixing HTTP refusals into decision statuses would make the label set
  depend on two vocabularies. (2026-12-10)
