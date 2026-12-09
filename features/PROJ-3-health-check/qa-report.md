# QA Report: PROJ-3 Health Check (#19)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** the head of `factory/19` (the PR's checks name the exact commit)

## Result
**Production-ready:** Yes, provided the E2E run in the PR's CI is green (AC-12 can only be shown there: the factory job has no Docker daemon)
- Acceptance criteria: 12 of 13 passed locally; AC-12 written and compiled, its result is the CI run of the PR
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `/livez` answers 200 `{"status":"up"}` while `db` is down (`HealthApiTest`, `ServeHealthTest` with an unmigrated database, E2E with PostgreSQL stopped).
- ✅ AC-2: `/readyz` 200 only with `db` up and migration `2` applied, otherwise 503; bodies are exactly `{"status":"up"}` / `{"status":"down"}` (`HealthApiTest`, `ServeHealthTest`, `OvaServerTest`).
- ✅ AC-3: no header, empty token, wrong token, other scheme, header without scheme → 401 `HEALTH_TOKEN_REFUSED` with `WWW-Authenticate: Bearer`, no component data in the body (`HealthApiTest`).
- ✅ AC-4: with the token, JSON with `status`, `version`, `commit`, `checks`; one entry per configured component, each with `status`, `critical` and `latencyMs` or `error`; every answer validated against the OpenAPI document (`HealthApiTest`, `ServeHealthTest`: only `db` without gateway/OFC, all three with both).
- ✅ AC-5: critical down → `down`/503; only non-critical down → `degraded`/200 (`HealthChecksTest`, `HealthApiTest`).
- ✅ AC-6: `db` needs `SELECT 1` within 2 s and migration `2` applied; unreachable → `connection failed` within 3 s; a test fails if a newer migration file is added without raising the constant (`DatabaseComponentTest`, `DatabaseMigratorIntegrationTest`, `SchemaVersionTest`).
- ✅ AC-7: `gateway-jwks` follows `GatewayKeys.hasUsableCopy()`, not critical; down → `degraded`, `/readyz` 200 (`HealthChecksTest`, `ServeHealthTest`).
- ✅ AC-8: `ofc` asks `<base>readyz` with the path prefix (`/ofc/readyz`) through the fetcher; only exactly 200 is up (204, 302, 503 → `status N`; refused host, closed port → down) (`OfcComponentTest`, `FetchLocationTest`).
- ✅ AC-9: a hanging component is `down` with `timeout` within the limit; components run side by side; the OFC check with a 10 s delay ends in under 3.5 s (`HealthChecksTest`, `OfcComponentTest`). The E2E test also checks that every probe answers within 5 s. A database that accepts the connection but never answers, and a database that stops answering while the pool holds connections (like `docker pause`), are `db` `down` with `timeout` on every call; a refused connection, also after the pool held connections, stays `connection failed` (`DatabaseComponentTest`).
- ✅ AC-10: `version`/`commit` are `OVA_VERSION`/`OVA_COMMIT`, which the Dockerfile sets from `APP_VERSION`/`GIT_COMMIT` (`HealthConfigurationTest`, `ServeHealthTest`); the E2E test compares them with the image's labels and `GITHUB_SHA`.
- ⏳ AC-12: `HealthE2eTest` covers all three endpoints, 401, the OFC stand-in answering and then stopped (`degraded`, `/readyz` 200) and `docker compose stop db` (`/readyz` 503, `/health` `down` 503), then starts `db` again. Runs in the PR's CI.
- ✅ AC-11: `HEALTH_TOKEN` stops `ova serve` with exit code 2 and "HEALTH_TOKEN is not supported: put the token into a file and set HEALTH_TOKEN_FILE to its path"; the value is not printed (`HealthConfigurationTest`, `ServeHealthTest`).
- ✅ AC-13: answers and stderr of `ova serve` checked for the token; errors are fixed texts, never exception messages (a thrown `password=…` message becomes `check failed`) (`HealthApiTest`, `ServeHealthTest`, `HealthChecksTest`).

## Edge Cases
- ✅ EC-1: without gateway and OFC only `db` is listed (`ServeHealthTest`).
- ✅ EC-2: token file unset, blank, missing, a directory or empty → warning at start, `/health` always 401, `/livez` 200 (`HealthConfigurationTest`, `HealthApiTest`, `ServeHealthTest`).
- ✅ EC-3: 50 concurrent requests → never more than one check of a component at a time; a result is reused for 2 s; a check that was cut off and still hangs is not joined by a second one (`HealthChecksTest`).
- ✅ EC-4: an unmigrated database → `db` `migration pending`, `/readyz` 503; after `migrate` 200 (`ServeHealthTest`, `DatabaseComponentTest`).

## Bugs
- None open. Found and fixed during the build: the "still running" state of a cut-off check was read from a cancelled `Future`, which reports done at once; it is now tracked separately (covered by `aHangingCheckIsNotJoinedByASecondOne`).
- Fixed after acceptance round 1 (AC-9): a database that does not answer was reported as `connection failed`, because the pool gives up with a `SQLTransientConnectionException`, not a `SQLTimeoutException`. It is now `timeout` unless a connection attempt failed for another reason (covered by `timeoutWhenTheDatabaseAcceptsButNeverAnswers`, `tellsATimeoutFromAFailedConnectionAttempt`).
- Fixed after acceptance round 2 (AC-9): a paused database with pooled connections was reported as `connection failed` for the first checks. The pool drops the unanswered pooled connection and reports that as the cause (SQLState `08003`), and a query on a connection used shortly before ran into the read timeout, which fell into the generic branch. Both now count as `timeout`. A test proxy in front of PostgreSQL that pauses (keeps connections open, answers nothing) or stops (drops and refuses connections) covers both sides (`timeoutWhenADatabaseWithPooledConnectionsStopsAnswering`, `connectionFailedWhenADatabaseWithPooledConnectionsStops`).

## Security
- The token is compared as SHA-256 digests with `MessageDigest.isEqual` (no content or length leak); it is never logged or echoed, `HealthSettings.toString()` hides it.
- The OFC address comes only from configuration and goes through the Section 13 fetcher (allowlist, no redirects, size and time limits); no URL is taken from a request.
- Public probes cannot multiply load: `/readyz` uses the same shared, single-flight checks as `/health`.
- `/health` answers are `no-store`; component errors are fixed texts without hosts, roles, URLs or exception messages.

## Automated Tests
- Unit/integration (in `./mvnw verify`, embedded PostgreSQL): `SchemaVersionTest`, `DatabaseMigratorIntegrationTest` (2 new), `FetchLocationTest` (1 new), `HealthChecksTest` (15), `DatabaseComponentTest` (3), `OfcComponentTest` (7), `HealthConfigurationTest` (5), `HealthApiTest` (6), `ServeHealthTest` (5), `OvaServerTest` and `ProblemCatalogueTest` updated. Server module: 127 tests, all green; coverage and Error Prone + NullAway green.
- E2E (`./mvnw -pl off-evaluator-e2e -Pe2e verify` in CI): `HealthE2eTest` (5, ordered).

## Screenshots
- None: the feature has no user interface (HTTP API only).
