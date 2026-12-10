# PROJ-13: Application observability

**Status:** Planned
**Type:** Product
**Created:** 2026-12-10

## Dependencies
- PROJ-2 (CI and test environment): `deploy/compose.test.yml` and the E2E run
- PROJ-3 (health check): `/livez`, `/readyz`, `/health` and the health checks
- PROJ-4 (trust policy store): `ova migrate`, `ova pseudonymise` and its rule that the old `sub` appears in neither its output nor its log line (PROJ-4 AC-27); the store's queries
- PROJ-5 (gateway authentication and policy API): the routes under `/v1/`, the problem catalogue, the gateway JWKS cache, token refusals, publishing and retiring versions
- PROJ-6 (resolvers): the sources, the one fetcher, the artifact cache
- PROJ-7 (evaluation): `POST /v1/evaluations`, the decision, the in-flight byte budget and `503 EVALUATION_CAPACITY`, the supported definitions
- PROJ-8 (policy drafts): `POST /v1/policies/drafts` and its fetches
- PROJ-9 and PROJ-15 (CLI): `ova evaluate` and `ova policy`, their results on stdout and messages on stderr

## User Stories
- As an operator of the combined deployment I want one JSON object per log line with stable event names and a request id so that the deployment's log stack can collect and filter the OVA's logs without parsing text.
- As an operator I want to follow one request through the gateway's, the OVA's and the OFC's logs so that I can explain a refused or slow evaluation.
- As an operator I want metrics on requests, evaluations, the memory budget, resolver fetches, the gateway JWKS, policy changes, the database and memory so that I can alert on failures and see whether the OVA keeps its budgets.
- As a caller who kept a decision I want the operator to find its log line by the decision's `id` so that a question about one decision can be answered.
- As an organisation's data protection officer I want the OVA's logs to hold no tokens, request bodies, policy or report content, key material, query strings or organisation, and a `sub` only where a policy was changed, so that collecting them creates no new risk.

## Out of Scope
- Shipping logs and metrics, dashboards, alerts and log retention (the combined deployment).
- Tracing (e.g. OpenTelemetry spans).
- Log files, rotation or sampling; a text log format or a `--log-format` option.
- `org` in log lines; `sub` outside the policy-change events (AC-6).
- Metric labels with an organisation, `sub`, id, digest, URL, host or definition URI.
- The request id inside the decision or the evaluation record (their format belongs to the specification).
- Forwarding `X-Request-Id` anywhere but the OFC (AC-9).
- Authentication on the management port (the deployment keeps it internal).
- Events and metric values of request building (`kind` `built`) and open trust: PROJ-11 and PROJ-12 add them to the catalogue and the metrics.
- The conformance adapter: its stdout is the off-conformance protocol and stays as it is.
- `observability` and `watchdog` in `.factory/delivery.json`: unchanged, nothing is deployed from this project.

## Acceptance Criteria

### Log lines
- [ ] AC-1: Given `ova serve`, then every line it writes is one JSON object on stdout with `ts` (RFC 3339, UTC, milliseconds), `level` and `event` (a stable dotted name, e.g. `evaluation.decided`); the event's own fields are top-level members with their JSON types (numbers as numbers, lists as arrays), never text inside a message. This includes the start warnings (e.g. a missing `HEALTH_TOKEN_FILE`) and the reason a start fails, which keeps its exit code and names the setting or the port; only picocli's usage errors (an unknown option, a missing argument) stay plain text on stderr.
- [ ] AC-2: Given `ova migrate` and `ova pseudonymise`, then their log lines, failures included, are the same JSON objects on stderr, and stdout carries only their results; PROJ-4 AC-27 still holds (the old `sub` in neither output nor log line).
- [ ] AC-3: Given `ova evaluate` and `ova policy`, then their messages (the decision summary, issues, errors) stay readable text on stderr as in PROJ-9 and PROJ-15, and stdout carries only their results; at the default level they write no log line, and any log line they write is a JSON object as in AC-1 on stderr.
- [ ] AC-4: Given `OVA_LOG_LEVEL` (`ERROR`, `WARN`, `INFO` or `DEBUG`, default `INFO`), then no command writes a log line below that level; any other value makes the command exit with `2` and name the setting.
- [ ] AC-5: Given a log line of a library (e.g. Jetty, Javalin, HikariCP, Flyway), then it is written only at `WARN` or above, as the event `library.log` with `logger` and `message`; an exception it carries is logged as in AC-7.

### Identity and errors
- [ ] AC-6: Given a policy change (`POST /v1/policies` or `POST /v1/policies/sha256/{hex}/retire`) whose token was accepted, then its event has `action` (`published` or `retired`), `result`, the problem `code` when it was refused, the `digest` of the version when known, and `sub` with the caller's gateway `sub`, whatever the outcome. No other event has `sub`, and no event has `org` or any other claim value.
- [ ] AC-7: Given an unexpected error (an answer `500 INTERNAL_ERROR`, or an error outside a request), then its event has `error` with the exception class and `stackTrace` with every frame (class, method, line) and the class of each cause, and never an exception message. Given an expected refusal (`4xx`, `503`), then its event has the problem code and no trace.

### Request ids and access log
- [ ] AC-8: Given a request with an `X-Request-Id` of 1 to 128 characters from `[A-Za-z0-9._-]`, then that value is the request id; otherwise the OVA generates one that matches the same rule. Every log line written while the request is handled has it as `requestId`, and every response, probes and public routes included, returns it in `X-Request-Id`.
- [ ] AC-9: Given an evaluation or a policy draft that fetches from the OFC (`OVA_OFC_BASE_URL`: artifacts and issuer-directory lookups), then each of those fetches sends the request id in `X-Request-Id`. Fetches from mirrors, `id` locations and issuer JWKS URLs, the gateway JWKS refresh and the health checks send no `X-Request-Id`.
- [ ] AC-10: Given a request, then `http.request` is logged with `method`, `route` (the route template, e.g. `/v1/policies/sha256/{hex}`, never the concrete path or a query string), `status`, `code` (the problem code, when there is one) and `durationMs`: at `INFO` for the signed-in routes (`/v1/caller`, every `/v1/policies…` route, `POST /v1/evaluations`), their `401` and `403` answers included, and at `DEBUG` for `/livez`, `/readyz`, `/health`, `/openapi.json` and `/v1/definitions/supported`.

### Events
- [ ] AC-11: Given an evaluation that ends with a decision, then its event has the decision's `id`, `kind` (`supplied`), `evaluationStatus`, `result` (`null` when there is none), the distinct error codes as an array, the number of reports, the resolved bytes and `durationMs`, at `INFO`. An evaluation the caller cancelled by closing the connection, and one refused before it started (`4xx`, `503 EVALUATION_CAPACITY`), each have an event of their own with the reason or the problem code.
- [ ] AC-12: Given the existing log lines of PROJ-3 to PROJ-9 and PROJ-15, then each becomes a catalogue event with its values as JSON members, at least: every artifact fetch and draft fetch (`source`, `scheme`, `host`, `path`, the answer and `durationMs`; never a query string); the gateway JWKS fetched, failed and refused; a token refused (the failed check, never the token or a claim); a signed-in call refused because no gateway JWKS is fresh enough; the policy store unavailable (SQL state); a policy draft (issuers, keys, notes, outcome, `durationMs`); `ova serve` started (version, commit, API port, metrics port or none, number of supported definitions) and stopping; the results of `ova migrate` and `ova pseudonymise`.
- [ ] AC-13: Given an artifact fetch, then its event is at `DEBUG` when it got the artifact or a not-found answer (`404`, `410`), and at `WARN` when it failed otherwise (timeout, refused connection, TLS, too large, another status, a redirect); draft fetches stay at `INFO`.

### Event catalogue and redaction
- [ ] AC-14: Given the catalogue in `off-evaluator-server/src/main/resources/logging/`, then it lists every event that `ova serve` and the `ova` commands log, with its level and fields; a test fails when the code logs an event the catalogue does not list, or a field the catalogue does not name for that event.
- [ ] AC-15: Given the catalogue, then no event has a field for a token, a request body, policy or report content, key material, a URL's query string, `org` or a claim value other than `sub` in the policy-change events (AC-6). Given the JSON encoder, then unit tests show that an exception (and each of its causes) whose message holds a planted value is logged without that value (AC-7), and that a URL is logged with its scheme, host and path only.

### Metrics
- [ ] AC-16: Given `OVA_METRICS_ENABLED` is `false` (the default), then no management port is opened; given it is `true`, then Prometheus text format is served at `GET /metrics` on `OVA_METRICS_PORT` (default `9464`), and the API port answers `404` for `/metrics`. Any other value of `OVA_METRICS_ENABLED`, an `OVA_METRICS_PORT` that is not a whole number from 1 to 65535, or a metrics port equal to the API port, makes `ova serve` exit with `2` and name the setting.
- [ ] AC-17: Given metrics are on and the management port is already in use, then `ova serve` does not start, names the port and exits as it does when the API port is in use; given metrics are off, the port is never touched.
- [ ] AC-18: Given metrics are on, then they include at least:
  - `ova_http_requests_total` (`route`, `method`, `status`, `code`) and `ova_http_request_duration_seconds` (`route`, `method`);
  - `ova_evaluations_total` (`kind`, `status`, `result`), `ova_evaluation_errors_total` (`code`, one count per distinct error code of a decision), `ova_evaluation_duration_seconds` (`kind`) and the histogram `ova_evaluation_resolved_bytes`;
  - `ova_evaluation_memory_bytes` (`state`: `in_use`, `limit`) and `ova_evaluation_admissions_total` (`result`: `immediate`, `waited`, `refused`);
  - `ova_artifact_resolutions_total` (`source`: `supplied`, `store`, `cache`, `ofc`, `mirror`, `id`; `result`), `ova_artifact_fetch_duration_seconds` (`source`) and `ova_fetch_cache_bytes`;
  - `ova_gateway_jwks_fetches_total` (`result`) and `ova_gateway_jwks_age_seconds` (the age of the cached copy; absent while there is none);
  - `ova_policy_changes_total` (`action`: `published`, `retired`; `result`; `code`), `ova_policy_drafts_total` (`result`, `code`) and `ova_draft_fetches_total` (`source`, `result`);
  - `ova_db_pool_connections` (`state`: `active`, `idle`, `pending`) and `ova_db_query_duration_seconds` (`query`, from a fixed set of query names);
  - `ova_definitions_supported` (the number read from `OVA_DEFINITIONS_DIR`);
  - `ova_build_info` (`version`, `commit`);
  - the standard JVM and process metrics, including `process_resident_memory_bytes`.
- [ ] AC-19: Given any metric, then every label value comes from a fixed set (route templates, methods, statuses, problem and error codes, decision values, sources, results, actions, states, query names, the JVM's own names) or the build; no label holds an organisation, `sub`, id, digest, URL, host or definition URI.
- [ ] AC-20: Given a test that scrapes `/metrics`, runs one supplied evaluation that fetches from an OFC stand-in, one evaluation refused with a problem, one policy publish and one draft, and scrapes again, then the counters changed exactly by what happened.

### Test environment, limits and documentation
- [ ] AC-21: Given the test environment (`deploy/compose.test.yml`), then the OVA runs with metrics on and the management port published on the runner; the E2E tests check that every log line of the OVA container is a JSON object with `ts`, `level` and `event`, and that `/metrics` answers with `ova_build_info` naming the image's version.
- [ ] AC-22: Given the test environment with metrics on (container limit 1 GB, the image's JVM settings), when the OVA has received no request other than the probes (`/livez`, `/readyz`) since it started and 10 s have passed since `/readyz` answered `200`, then `process_resident_memory_bytes` from `/metrics` is at most 268,435,456 (256 MiB).
- [ ] AC-23: Given `docs/operations.md`, then it lists `OVA_LOG_LEVEL`, `OVA_METRICS_ENABLED` and `OVA_METRICS_PORT` with their values and defaults, the metrics with their labels, the pointer to the event catalogue, that `X-Request-Id` is forwarded only to the OFC, and the requirement that the combined deployment never routes the management port through the gateway.

## Edge Cases
- EC-1: An `X-Request-Id` that is empty, longer than 128 characters or has other characters → ignored; a new id is generated, logged and returned.
- EC-2: stdout is closed or full → requests keep being answered; no request fails or waits because of logging (lines may be lost).
- EC-3: A request to a path no route matches → `http.request` and the metrics use one fixed route value for unmatched paths, never the path.
- EC-4: The caller closes the connection during an evaluation → the cancellation event and `http.request` with the status the OVA recorded and `durationMs`; no error event.
- EC-5: A `sub` with quotes, backslashes, control or non-ASCII characters → valid JSON, escaped by the encoder.
- EC-6: `OVA_LOG_LEVEL` invalid when `ova serve` starts → the start failure is one JSON line at `ERROR` on stdout naming the setting, then exit `2`.
- EC-7: An evaluation with 10,000 `reportResources` fetched from the OFC → at `INFO` one evaluation event and one `http.request`, not one line per fetch (AC-13).
- EC-8: A problem or error code added later → it becomes a label value from the code's fixed sets, never an error.

## Load and limits
- **Expected load:** at `INFO`, two lines per signed-in call (`http.request` and the call's own event) plus rare start, JWKS and store events; per-fetch lines only at `DEBUG` or for failures. Probes every few seconds log at `DEBUG` only. A scrape every 15 to 60 s by the combined deployment; a few hundred series, bounded by the fixed label sets.
- **Limits:** idle RSS at most 256 MiB with metrics on (AC-22, the PRD's budget); logging never fails or holds a request (EC-2).

## Technical Constraints
- None beyond `docs/stack.md`, which already fixes SLF4J with Logback and the OVA's own JSON encoder, and the Prometheus Java client 1.x on the JDK's HTTP server.

## Open Questions
- [ ] _none_

## Product Decisions
- **The OFC's PROJ-13 is the model** (2026-12-10): same stack and the same combined deployment, so the same line format, request-id rule and metric conventions; the event catalogue lives in resources, not in `docs/operations.md`, because no test reads `docs/` (`docs/stack.md`).
- **`sub` only on policy changes** (2026-12-10): who published or retired a version is visible in the log stream; for every other call the request id leads to the gateway's access log, which holds the identity. `org` is never logged.
  - Rejected: `sub` on every signed-in call, because every evaluation would be tied to a person and `ova pseudonymise` cannot reach log lines.
  - Rejected: no identity at all, because a policy change would be traceable only through the store or the gateway log.
- **Unexpected errors log stack frames without messages** (2026-12-10): the frames locate the failing line, and no request or policy content can leak through an exception message (Jackson and off-core messages can quote both).
  - Rejected: the full trace with messages (as the OFC), because it breaks the rule that no request body or policy content is logged.
  - Rejected: the exception class only (as before), because a `500` could then not be diagnosed without reproducing it.
- **`http.request` at `INFO` for signed-in routes, `DEBUG` for public routes and probes** (2026-12-10): signed-in calls are the traffic operators investigate; probes would drown the log.
  - Rejected: the OFC's split by read and write, because the OVA's main traffic, evaluations, is a `POST` that writes nothing.
- **Command output** (2026-12-10): `ova serve` writes only JSON lines on stdout, start failures included, so the log collector never meets plain text; `ova migrate` and `ova pseudonymise` log JSON on stderr; `ova evaluate` and `ova policy` keep their readable messages and write no log lines at the default level.
  - Rejected: readable text by default with `--log-format json` (as the OFE), because it adds an option and a second encoder for tools that hardly log.
- **Request ids** (2026-12-10): taken over under the OFC's rule or generated, returned on every response and forwarded only to the OFC; the evaluation event logs the decision's `id`, so a kept decision leads to its log line. Mirrors, `id` locations and issuer JWKS URLs are third parties and get no request id.
- **The full metric list** (2026-12-10), including policy, draft and database query metrics.
  - Rejected: a trimmed list without them, because policy changes and drafts would be visible only as HTTP routes and slow store queries not at all.
- **The idle-memory budget becomes a tested limit** (2026-12-10): 256 MiB RSS 10 s after ready, read from the process metric this feature adds. Measured on an OVA that has received only probes since it started, because the health checks of the test environment keep polling and the JVM does not shrink back after the other E2E tests (pre-check of `/to-factory`, 2026-12-10).
  - Rejected: no limit test, because a drift above the PRD's budget would show only in the combined deployment.
- **Redaction is checked through the catalogue and the encoder** (2026-12-10, cost-driver review): AC-14 lets the code log only the fields the catalogue names, AC-15 checks that the catalogue names no sensitive field and that the encoder drops exception messages and query strings.
  - Rejected: an end-to-end test that runs every flow with planted values (tokens, password, body, policy and report values, key material, `org`, an evaluating caller's `sub`, a URL with a query string) and searches every log line, because it is a large test for what the catalogue check and the encoder tests mostly cover; given up is the proof that no library line or exception path leaks a value in a real run.
- **Artifact fetches log at `DEBUG`, failures at `WARN`** (2026-12-10): an evaluation can fetch up to 10,000 artifacts; the metrics count them by source and result, and a failed fetch stays visible.
  - Rejected: every fetch at `INFO` (as before), because one large evaluation would write thousands of lines.

## Accepted cost drivers
- AC-18 to AC-20 "the full metric list" (notable): about 20 instrumentation points across core and server, the core reporting through an interface so that it stays free of HTTP and deterministic; kept, because policy changes, drafts and slow store queries need their own series to be alerted on (2026-12-10).
- AC-22 "idle RSS at most 256 MiB" (notable): may need a round of JVM or thread-pool tuning before the PR passes; kept, because the PRD's budget would otherwise stay unchecked until the combined deployment (2026-12-10).
- AC-9 "`X-Request-Id` forwarded to the OFC" (notable): the request id travels as a plain value through evaluation, resolver and drafts into the one fetcher in the core; kept, because gateway → OVA → OFC is the combined deployment's main path for following a request, and the OFC already takes the id under the same rule (2026-12-10).
