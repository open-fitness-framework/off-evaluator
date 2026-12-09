# Design: PROJ-3 Health Check

**Spec:** [spec.md](spec.md)

## A) Components

```
off-evaluator-core
+-- db: the newest migration shipped with the OVA (a fixed value, checked by a test against the
|       migration files), and a query that tells whether it is applied
+-- fetch: the address "<OFC base>readyz" built from the configured OFC base

off-evaluator-server
+-- config
|   +-- HealthConfiguration     HEALTH_TOKEN refused, HEALTH_TOKEN_FILE read once at start,
|                               OVA_VERSION / OVA_COMMIT (from the image's APP_VERSION / GIT_COMMIT)
+-- health
|   +-- HealthComponent         name, critical or not, one check
|   +-- DatabaseComponent       db: SELECT 1 within the limit, then the newest migration applied
|   +-- GatewayJwksComponent    gateway-jwks: the PROJ-5 JWKS cache holds a copy younger than the max age
|   +-- OfcComponent            ofc: GET <OVA_OFC_BASE_URL>readyz through the Section 13 fetcher
|   +-- HealthChecks            runs the components: one check at a time per component, results
|                               shared for 2 seconds, each check cut off after 3 seconds
+-- http
|   +-- OvaServer               /livez (always 200), /readyz (critical components), /health (token)
+-- cli
    +-- ServeCommand            wires the components that are configured; refuses HEALTH_TOKEN

off-evaluator-e2e
+-- HealthE2eTest               the three endpoints against the built image, a stopped PostgreSQL,
                                a reachable and an unreachable OFC
+-- E2eOfc                      a small OFC stand-in on the CI runner that answers <base>readyz

deploy/compose.test.yml         OFC base URL pointing at the stand-in, healthcheck of ova on /livez
```

## B) Data Model

Nothing is stored. The db check reads Flyway's own history table to see whether the newest migration shipped in the image has been applied successfully. Results of the checks are kept in memory for at most 2 seconds.

The `/health` answer (documented in the OpenAPI document):
- `status`: `up` (all up), `degraded` (only non-critical components down, HTTP 200) or `down` (a critical component down, HTTP 503);
- `version`, `commit`: exactly the values the image was built with;
- `checks`: one entry per configured component, keyed by its name (`db`, `gateway-jwks`, `ofc`), each with `status` (`up`/`down`), `critical` (true/false) and either `latencyMs` (when up) or `error` (when down, a short fixed text such as `timeout`, `connection failed`, `migration pending`, `no current copy`, `status 503`; never an exception message, URL or credential).

## C) Technical Decisions

- **One set of checks behind `/readyz` and `/health`.** `/readyz` asks only the critical components (today `db`) and answers `{"status":"up"}` / `{"status":"down"}` as before, so the probe body stays free of details. `/health` asks all configured components.
- **Time limits:** every check runs on its own virtual thread and counts as `down` with `error: "timeout"` after 3 seconds; the components run side by side, so an endpoint answers in about 3 seconds at worst, well inside the 5 seconds of AC-9. The database pool already gives up on a connection after 2 seconds; the query gets its own 2-second limit. The OFC call uses the fetch settings of PROJ-6 (allowlist, extra CA file, `OVA_FETCH_TIMEOUT`), but at most 3 seconds.
- **No parallel checks against one component (EC-3):** each component has at most one check in flight; callers that arrive meanwhile wait for the same result, and a finished result is reused for 2 seconds. If a check is still hanging after its 3 seconds, the next request does not start another one; it gets `timeout` again until the hanging one has ended.
- **Newest migration:** the newest version shipped in `db/migration` is a constant in the core, and a unit test fails if a migration file with a higher version is added without raising it. So `ova serve` needs no classpath scan and does not load Flyway; the check is one small query on Flyway's history table (version applied with success). A missing history table (nothing migrated yet) counts as `migration pending` (EC-4).
- **gateway-jwks** reuses `GatewayKeys.hasUsableCopy()` from PROJ-5; it is only listed when a gateway is configured, never critical.
- **ofc** asks `<OVA_OFC_BASE_URL>readyz` (the base keeps its path prefix) with one `GET` through the OVA's fetcher, no redirects; only an answer of exactly 200 counts as up. Only listed when an OFC is configured, never critical.
- **Token:** `HEALTH_TOKEN_FILE` is read once at start (one trailing line break ignored). Missing, unreadable or empty → a warning on stderr naming the setting, and `/health` answers 401 to everyone (EC-2). A `HEALTH_TOKEN` environment variable stops `ova serve` with exit code 2 and a message to use `HEALTH_TOKEN_FILE` (AC-11). The comparison is constant-time.
- **401 without details:** a problem response `HEALTH_TOKEN_REFUSED` (RFC 9457, fixed title and detail, `WWW-Authenticate: Bearer`), the same whether the header is missing, malformed or the token is wrong.
- **Version and commit:** the Dockerfile already turns the build arguments `APP_VERSION` and `GIT_COMMIT` into `OVA_VERSION` and `OVA_COMMIT`; `/health` returns them unchanged. Run outside the image, both are `unknown`.
- **Nothing secret in answers or logs:** errors are fixed texts; the checks do not log per request, and the token is never logged or echoed. All three endpoints send `Cache-Control: no-store`.
- **E2E in CI:** the E2E run on the runner serves a stand-in OFC (`http://e2e-ofc.test:18444/ofc/`, with a path prefix) like the existing test gateway; the test first sees `ofc` up, then stops the stand-in and sees `degraded` with `/readyz` 200. For the stopped PostgreSQL it runs `docker compose -p factory-test -f deploy/compose.test.yml stop db` (the project name used by factory-pipelines' test environment), checks `/readyz` 503 and `/health` `down` 503, and starts the database again before it ends. `commit` and `version` are compared with the labels of the image under test.

## D) Dependencies

None new.

## E) Backend Needed?

Yes: three HTTP endpoints of `ova serve`.

## F) Operations

- **New dependencies → health check:** none new; this feature builds the components already listed in `health.components` (`db` critical, `gateway-jwks` and `ofc` not critical).
- **New state:** none.
- **New secrets (names only):** none; `HEALTH_TOKEN_FILE` is already in `docs/operations.md`.
- **Feature flag:** none.
- **Pipeline files changed:** `deploy/compose.test.yml` (OFC base URL of the stand-in, its host on the allowlist, healthcheck on `/livez`). `.github/` and `.factory/delivery.json` stay unchanged.

## Decision Log

- **Decision:** newest migration as a constant guarded by a test | **Alternative:** ask Flyway at every check (classpath scan) | **Trade-off:** one constant to raise with every migration (the test reminds), but `ova serve` keeps not loading Flyway and the check stays one cheap query (2026-12-09)
- **Decision:** `checks` as an object keyed by component name | **Alternative:** an array of entries with a `name` | **Trade-off:** a caller reads `checks.db.status` directly; names are unique anyway (2026-12-09)
- **Decision:** token file read once at start | **Alternative:** read on every request | **Trade-off:** a new token needs a restart, but no file access per request and one clear warning at start (2026-12-09)
- **Decision:** results shared for 2 seconds | **Alternative:** no cache, only one check in flight | **Trade-off:** a state change shows up to 2 seconds later, but a burst of probes costs one check per component (2026-12-09)
- **Decision:** E2E stops PostgreSQL with `docker compose` from the test | **Alternative:** a second compose project without a database | **Trade-off:** depends on the project name `factory-test` of factory-pipelines v0.4.0 (overridable with `E2E_COMPOSE_PROJECT`), but tests the real image and database (2026-12-09)

## Implementation

- **Core:** `SchemaVersion` holds the newest shipped migration (`2`) and checks Flyway's history table with one query (a missing table counts as not applied); a unit test compares the constant with the files in `db/migration`. `FetchLocation.readyz()` builds `<base>readyz` and keeps the path prefix.
- **Server, package `health`:** `DatabaseComponent`, `GatewayJwksComponent`, `OfcComponent` and `HealthChecks` as planned. A check that has been cut off and still hangs is reported as `timeout` again until it ends; a check that throws is `down` with `check failed` (never the exception's message).
- **Server, HTTP:** `HealthApi` serves `/livez`, `/readyz` and `/health`; `/health` answers the new problem `HEALTH_TOKEN_REFUSED` (401, `WWW-Authenticate: Bearer`) for every missing, malformed or wrong token. The scheme `Bearer` is accepted in any case. `/health`, its schema and the problem are in the OpenAPI document.
- **`ova serve`:** builds `db` always, `gateway-jwks` only with a gateway and `ofc` only with `OVA_OFC_BASE_URL`; `HEALTH_TOKEN` stops it with exit code 2.
- **E2E:** `HealthE2eTest` and the OFC stand-in `E2eOfc` (port 18444). The token is the test value in `deploy/test-secrets/health-token`; `commit` and `version` are compared with the labels of the image under test (`IMAGE`) and, in GitHub Actions, with `GITHUB_SHA`.
- **Compose:** besides the OFC settings, `ova` got a healthcheck on `/livez`. It uses bash's `/dev/tcp` so that it does not depend on `curl` in the runtime image.
- **Deviation:** none from the plan.
