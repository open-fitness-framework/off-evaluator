# PROJ-3: Health Check

**Status:** Planned
**Type:** Platform
**Created:** 2026-12-08

## Dependencies
- PROJ-2 (CI and test environment)
- PROJ-4 (trust policy store: brings `db` and its migrations)
- PROJ-5 (gateway authentication: brings the gateway JWKS cache behind `gateway-jwks` and the OVA's fetcher)
- PROJ-6 (resolvers: brings `OVA_OFC_BASE_URL` and the fetch settings that `ofc` uses)

## Prerequisites (human)
- [x] List of health components in `docs/operations.md` (section "Health") confirmed: `db` (critical), `gateway-jwks` (not critical, only with a gateway), `ofc` (not critical, only with an OFC)

## User Stories
- As the combined deployment I want to check after every deploy whether the OVA is ready and runs the right commit so that I can roll back automatically on failure.
- As an operator I want to see the state of every main component in a protected place so that I quickly know what failed when an alert comes in.

## Out of Scope
- Heartbeats and alerts (up to the combined OFE + OFC + OVA deployment)
- App metrics (`/metrics`, PROJ-13)

## Acceptance Criteria
- [ ] AC-1: Given the OVA runs, when `/livez` is requested, then it answers HTTP 200, even if a dependent component is down.
- [ ] AC-2: Given `db` is up and the newest Flyway migration in the image is applied, when `/readyz` is requested, then it answers HTTP 200; otherwise HTTP 503. In both cases the body contains no details about components or errors.
- [ ] AC-3: Given a request to `/health` without an `Authorization` header or with a wrong token, then the OVA answers HTTP 401 without details.
- [ ] AC-4: Given a request to `/health` with `Authorization: Bearer <token>`, where the token equals the content of the file named by `HEALTH_TOKEN_FILE`, then the OVA answers JSON with `status`, `version`, `commit` and `checks`; `checks` has exactly one entry per configured component (`db`; `gateway-jwks` only when a gateway is configured; `ofc` only when an OFC is configured), each with `status`, `critical` and `latencyMs` or `error`.
- [ ] AC-5: Given a critical component is down, when `/health` is requested, then `status` is `down` and the response is HTTP 503; if only a non-critical one is down, `status` is `degraded` and the response is HTTP 200.
- [ ] AC-6: Given `db` is checked, then it passes only if `SELECT 1` succeeds within its time limit and the newest migration in the image is applied.
- [ ] AC-7: Given a gateway is configured, then `gateway-jwks` is `up` while the gateway JWKS cache (PROJ-5) holds a copy younger than `OVA_GATEWAY_JWKS_MAX_AGE`, and `down` otherwise; it is never critical, so while it is down `/health` answers `status: degraded` with HTTP 200 and `/readyz` keeps answering 200.
- [ ] AC-8: Given an OFC is configured, then `ofc` is `up` while `GET <OVA_OFC_BASE_URL>readyz` (the base URL with `readyz` appended, as for artifacts in PROJ-6, e.g. `https://gateway.example/ofc/readyz`) answers 200 within the time limit, fetched through the OVA's fetcher (PROJ-5, with the PROJ-6 fetch settings), and `down` otherwise; it is never critical.
- [ ] AC-9: Given a component does not respond, when `/health` or `/readyz` is requested, then it counts as `down` with `error: "timeout"` after at most 3 seconds, and the endpoint answers within at most 5 seconds.
- [ ] AC-10: Given the image was built with `GIT_COMMIT` and `APP_VERSION`, then `/health` returns exactly these values in `commit` and `version`.
- [ ] AC-11: Given a `HEALTH_TOKEN` environment variable is set, then the OVA refuses to start with a log message saying to use `HEALTH_TOKEN_FILE`.
- [ ] AC-12: Given the E2E tests in CI, then they cover all three endpoints, including 401 without a token, a stopped PostgreSQL (`/readyz` 503, `/health` `down`) and an unreachable OFC (`/health` `degraded`, `/readyz` 200).
- [ ] AC-13: Given a health request, then neither the token nor component credentials appear in the response or the log.

## Edge Cases
- EC-1: A component from `health.components` is not configured in a given deployment (no gateway, no OFC) → it is left out of `checks`, not reported as down.
- EC-2: `HEALTH_TOKEN_FILE` is not set or not readable → `/health` always answers 401, the OVA still starts.
- EC-3: Many concurrent requests to `/health` → checks do not run several times in parallel against the same component (a short cache of a few seconds is allowed).
- EC-4: A migration in the image is not yet applied (`ova migrate` has not run) → `db` is down and `/readyz` answers 503 until it has run.

## Technical Requirements (optional)
- Format and rules: Software Factory conventions, section health check.
- Compose healthcheck in `deploy/compose.test.yml` on `/livez`.

## Open Questions
- [ ] _none_

## Product Decisions
- `/readyz` and `/livez` stay public without details, `/health` only with a token (2026-12-08).
- PROJ-3 comes after PROJ-4 to PROJ-6, because its components only exist then; PROJ-2 brings the minimal endpoints CI needs (2026-12-08).
- `ofc` asks `<OVA_OFC_BASE_URL>readyz`, not `/readyz` at the host's root: the base URL may carry a path prefix (PROJ-6 AC-1), and the root may belong to a gateway in front of the OFC (2026-12-09).
- The list of health components (`db` critical; `gateway-jwks` and `ofc` not critical, each only when configured) is confirmed by the human (2026-12-09).
