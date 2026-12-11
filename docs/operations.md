# Operations: off-evaluator

> Created by `/init` on 2026-12-08. Basis: the Software Factory operations conventions (`conventions/README.md` in the factory repo).
> Where nothing is stated, the convention applies. Every deviation is in `.factory/delivery.json` and listed under "Deviations" below with a reason.
> **Never put secret values here**, only their names.

**Operating mode:** delivered, not deployed. The OVA is delivered as the image `ghcr.io/open-fitness-framework/off-evaluator` (`linux/amd64`, `linux/arm64`) and as a runnable JAR, and deployed by the combined OFE + OFC + OVA deployment (its own project, not yet set up), which owns environments, hosts, secrets, backups, the authentication gateway and monitoring. Only the CI test environment runs here; this document records what the combined deployment needs to know to run the OVA.

## 1. Environments and placement

| Environment | Host | Domain | Port (127.0.0.1) | Trigger | Data |
|---|---|---|---|---|---|
| test | GitHub runner (CI only) | – | – | every PR (from PROJ-2) | test values from `deploy/compose.test.yml`; issuer and gateway keys generated at test time (the E2E run serves the gateway JWKS from the runner host as `http://e2e-gateway.test:18443/jwks.json` and an OFC stand-in as `http://e2e-ofc.test:18444/ofc/`, and stops the `db` service of the Compose project `factory-test` to test the health check; the OVA's metrics on `http://localhost:9464/metrics` and a second OVA, `ova-idle`, on ports `8081` and `9465` for the idle memory check, PROJ-13); later the OFC example environment with the specification's examples |

Staging, production, hosts, domains and ports belong to the combined OFE + OFC + OVA deployment. `environments` in `.factory/delivery.json` keeps only `test`.

Server provisioning: none in this project (no hosts of its own; `provisioning` in `.factory/delivery.json` is left at its default and unused).

## 2. Orchestration tier and resources

- **Tier:** none of its own. `tier` in `.factory/delivery.json` is `compose` because the schema requires one; without staging and production nothing is deployed. How the OVA is run is decided by the combined deployment.
- **Reason:** operating mode "delivered, not deployed" (top of this document); the OVA is one service of the combined deployment, which chooses the tier for the whole stack.
- **Target tier later:** none for this project.
- **Capacity of the factory server:** not applicable; no environment of the OVA runs on the factory server.
- **Image:** the CI image built by the delivery pipeline is for `linux/amd64` only (`image.platforms` in `.factory/delivery.json`) and is never pushed, because there is no staging. The published multi-platform image (`linux/amd64`, `linux/arm64`) comes from the release workflow `.github/workflows/release.yml` (factory-pipelines v0.5.0 Java release component, configuration `.factory/release.json`, PROJ-10): built once for both platforms, tested with the E2E suite, scanned, and pushed by digest after the approval, tagged `X.Y.Z` and `X.Y`, never `latest`.
- **Ports:** HTTP API on container port `8080` (the port the CI test environment uses, `environments.test.url`); management port for metrics `9464` when enabled (section 5), never exposed through the gateway.
- **Resources per instance** (for the combined deployment):
  - **memory:** 1 GB container limit; the JVM is sized with `-XX:MaxRAMPercentage=60`; idle RSS at most 256 MB. One evaluation may hold up to `OVA_EVALUATION_MAX_TOTAL_BYTES` of pinned artifacts (default 64 MiB; off-core 0.2.0 keeps verified reports at more than 5 times their size, so 256 MiB does not fit in this heap), and the OVA bounds the bytes in flight across concurrent evaluations (`OVA_EVALUATION_MEMORY_BYTES`, default 80 MiB: one evaluation of the largest size plus its request, including fetch buffers); a call beyond that budget waits up to 10 s and then gets `503 EVALUATION_CAPACITY` with `Retry-After` (PROJ-7);
  - **CPU:** 1 vCPU;
  - **volumes:** no writable volume. One read-only mount: the folder of supported definition documents (`OVA_DEFINITIONS_DIR`, section 6), the same on every instance; the image ships no definitions. Caches (gateway JWKS, OFC bytes by digest) are bounded and in memory;
  - **several instances side by side:** yes. Instances share nothing but the database; policy versions are write-once with a unique constraint.
- **Commands:** `ova migrate` (Flyway migrations, run before a new version serves; never at `serve` start), `ova serve` (default command), the operator command `ova pseudonymise` (section 10) `ova evaluate` (PROJ-9: a request evaluated from files with trust policies given as files, no database, no network; a request's trust policy is authorized when its pinned digest is the SHA-256 of one of the `--policy` files, whatever `id` it pins (PROJ-14); e.g. `docker run --rm -v "$PWD":/work:ro ghcr.io/open-fitness-framework/off-evaluator:X.Y.Z evaluate --request /work/request.json --policy /work/policy.json --file /work/profile.json --json`) and `ova build-and-evaluate` (PROJ-11: a request built through the OFC's search and evaluated with one trust policy file or, with `--open-trust --policy-out <file>`, a generated open-trust policy written to that file (PROJ-12), no database, no gateway; e.g. `docker run --rm -v "$PWD":/work:ro ghcr.io/open-fitness-framework/off-evaluator:X.Y.Z build-and-evaluate --input /work/build.json --policy /work/policy.json --ofc https://catalogue.example.org/ --json`), all from the same image. The conformance adapter (PROJ-9) is a runnable JAR of its own for off-conformance; it is built and run in CI (`.github/workflows/conformance.yml`) and not part of the image.
- **Published files** (GitHub Release of each version, from the release workflow): `ova-X.Y.Z.jar` (the runnable JAR, `java -jar ova-X.Y.Z.jar --version` prints `ova X.Y.Z`), its CycloneDX SBOM `ova-X.Y.Z.cdx.json`, `ova-conformance-adapter-X.Y.Z.jar` (the conformance adapter), the image SBOMs (`*.spdx.json`) and `SHA256SUMS` over all of them, with attestations for the image and the JARs. The build itself names the JARs `off-evaluator-server-X.Y.Z-all.jar` and `off-evaluator-conformance-adapter-X.Y.Z-all.jar`; only the release renames them.

## 3. State, backup and restore

**State**, for the combined deployment (`state` in `.factory/delivery.json` stays empty because nothing runs here):

| Type | Name | Content | PITR |
|---|---|---|---|
| postgres | `ova` (its own database and role on the deployment's shared PostgreSQL instance) | the trust policy store: policy versions (exact bytes, organisation, policy id, `version`, digest, generated by open trust or not, retired or not), change records (`sub`, time, action), the Flyway schema history | not required for the OVA alone; covered at no extra cost if the shared instance gets it for the OFC |

- **Generated versions (open trust, PROJ-12):** every open-trust build (`trust: "open"` in `POST /v1/evaluations:build`) generates a policy `urn:ova:open-trust` whose `version` is the SHA-256 of its content, and adds it to the caller's organisation as a version of kind `generated`, with a change record (action `generated`, the caller's `sub`). So generated versions build up in each organisation's store, **one per distinct content** (the issuers, their keys and the profile's definitions): repeated builds with unchanged keys reuse the stored version and add nothing; a new key, issuer or profile adds one version of a few KiB. The policy lists (`GET /v1/policies`, `GET /v1/policies/versions`) show them with kind `generated`, and they are read, compared and retired like any version. **Retiring a generated version blocks exactly that content for open trust:** a later build that generates the same bytes is refused with `422 OPEN_TRUST_RETIRED`; a build whose issuers or keys changed generates other content and goes on.
- **Backup and restore:** up to the combined deployment. To back up: the `ova` database, in the instance's regular backup. Without it, a policy version lost between two backups cannot be pinned again: a re-run of a decision from that window ends with POLICY_UNAVAILABLE (policies cannot be supplied with a request), and administrators have to publish again.
- **Restore test, restic repository, offline copy of `RESTIC_PASSWORD`:** none in this project (`backup.enabled` is `false`); the combined deployment's backup covers them, including the restore test of the `ova` database.
- **Staging data:** no staging here. A staging environment of the combined deployment can start with an empty policy store (`ova migrate`) and publish test policies; no copy of production policies is needed.
- **Shared instance:** the OFC and the OVA can share one PostgreSQL instance, each with its own database and role (e.g. `jdbc:postgresql://db:5432/ofc` and `jdbc:postgresql://db:5432/ova`). Flyway histories, privileges, legal deletions and restores stay apart. The OVA adds a few kilobytes per policy version and a small connection pool; the OFC's sizing dominates the instance. If the instance is down, both report "not ready".
- **Not state:** the in-memory caches; they are rebuilt after a restart.
- **Erasure and backups:** a pseudonymised `sub` disappears from backups only when they expire. The combined deployment documents its backup retention, as for the OFC.

## 4. Health

Endpoints: `/livez`, `/readyz` (public, no details) and `/health` (only with `Authorization: Bearer <token>`, where the token is the content of the file named by `HEALTH_TOKEN_FILE`; a `HEALTH_TOKEN` environment variable stops the start).

- `/readyz` asks the critical components only (`db`); `/health` asks every configured one and answers `status` (`up`, `degraded` with HTTP 200, `down` with HTTP 503), `version` and `commit` (the image's `APP_VERSION` and `GIT_COMMIT`) and `checks` (per component `status`, `critical` and `latencyMs` or `error`). The format is in the OpenAPI document.
- Each check is cut off after 3 seconds (`error: "timeout"`); the components are checked side by side, so every probe answers within 5 seconds. Per component at most one check runs at a time, and a result is shared for 2 seconds.
- `HEALTH_TOKEN_FILE` is read once at start: a new token needs a restart. Missing, unreadable or empty → a warning at start and `/health` answers 401 (`HEALTH_TOKEN_REFUSED`) to everyone; the OVA still starts.
- The `ofc` check uses the fetch settings of section 6 (`OVA_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_CA_FILE`, `OVA_FETCH_TIMEOUT` up to 3 seconds); only exactly 200 counts as up, redirects are not followed.

| Component | Critical | What is checked |
|---|---|---|
| `db` | yes | connection to the policy store and the newest Flyway migration in the image applied |
| `gateway-jwks` | no | a gateway JWKS copy younger than `OVA_GATEWAY_JWKS_MAX_AGE` is cached; only when a gateway is configured. Without it, signed-in calls get `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After`; making it critical would take every instance out of service at once |
| `ofc` | no | `<OVA_OFC_BASE_URL>readyz` answers 200 (the base URL may carry a path prefix); only when an OFC is configured. Without it, supplied requests still evaluate; request building and open trust answer with a clear error |

**External dependencies without a health component** (not in `health.components`):

| Dependency | Why not checked |
|---|---|
| mirrors and `id` locations (`OVA_FETCH_MIRRORS`, `OVA_FETCH_ID_PREFIXES`; resolvers after the OFC, PROJ-6) | optional, any number, chosen per deployment; each is reached only when a request pins an artifact the earlier resolvers do not hold. An unreachable location excludes the report with REPORT_UNAVAILABLE or ends the evaluation with an error (Section 10.1), which the caller sees in the decision |
| issuer JWKS URLs and the OFC issuer directory (policy drafts, PROJ-8) | contacted only when an administrator builds a draft (`POST /v1/policies/drafts`): the directory at `<OVA_OFC_BASE_URL>v1/issuers?issuer=<uri>`, issuer JWKS at the URL the administrator names or the issuer URI. The URLs differ per draft and are not configuration. Every fetch goes through the one fetcher (`OVA_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_CA_FILE`, no redirects) with 256 KiB and 5 s each, at most 8 at a time and 30 s per call, and nothing is cached. A failure is reported to the administrator in that call (`422 DRAFT_FAILED`) |
| issuer JWKS of open trust (PROJ-12) | contacted only by an open-trust build (`trust: "open"` in `POST /v1/evaluations:build`, `ova build-and-evaluate --open-trust`): the JWKS of each distinct issuer the OFC listed for the pinned reports, at its `https` issuer URI without the fragment (never the directory's `jwksUrl`). The URLs differ per asset and are not configuration. Every fetch goes through the one fetcher (`OVA_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_CA_FILE`, no redirects) with 256 KiB and 5 s each, at most 8 at a time, at most 30 s and within `OVA_RESOLVE_DEADLINE` for all, and nothing is cached. An unreachable issuer is left out (its reports are excluded with `UNTRUSTED_ISSUER`) and named in `record.openTrust`; when no issuer is left, the build answers `422 OPEN_TRUST_NO_ISSUER` |
| the OFF gateway itself | it calls the OVA, not the other way round; the OVA only reads the gateway's JWKS (`gateway-jwks`) |
| GHCR, Maven Central, GitHub | build and release time only; nothing at run time |

## 5. Observability and watchdog

Logs, metrics, heartbeats and alerts are set up by the combined deployment; here `observability.enabled` is `false` and `watchdog.provider` is `none`. What the OVA provides for them:

- **Logs (PROJ-13):** one JSON object per line: `ts` (UTC, milliseconds), `level`, `event` (a dotted name), `requestId` while a request is handled, plus the event's typed fields; an exception adds `error` (its class), `stackTrace` (class, method and line of each frame) and `causes` (classes), never its message. `ova serve` writes to stdout; `ova migrate` and `ova pseudonymise` write the same lines to stderr, so that their stdout stays their result; the other commands print text. `OVA_LOG_LEVEL` sets the level (below). Library loggers only reach the log from `WARN` up, as the event `library.log` with the logger and the message; `http.request` is `INFO` for the signed-in API and `DEBUG` for probes, the OpenAPI document and unmatched paths (their route is `unmatched`). Writing a line never holds a request: lines go through a bounded queue that drops lines when it is full. The events with their levels and fields are listed in the catalogue `off-evaluator-server/src/main/resources/logging/events.json`; a test fails for any event, field or level that is not listed there, and this document points there instead of copying the list. Never logged: tokens, request bodies, report or policy content, key material, URL query strings, organisations, claim values (`sub` only in `policy.change`).
- **App metrics (PROJ-13):** Prometheus text format at `GET /metrics` on a management port of its own, off by default (`OVA_METRICS_ENABLED`, `OVA_METRICS_PORT`, below). The port has no sign-in: **the combined deployment never routes it through the gateway** and lets only its scraper reach it. Every label value comes from a fixed set or the build; no organisation, `sub`, id, digest, URL, host or definition URI is a label. The metrics and their labels:

  | Metric | Type | Labels |
  |---|---|---|
  | `ova_http_requests_total` | counter | `route` (route template or `unmatched`), `method`, `status`, `code` (problem code or `none`) |
  | `ova_http_request_duration_seconds` | histogram | `route`, `method` |
  | `ova_evaluations_total` | counter | `kind` (`supplied`, `built`), `trust` (`curated`, `open`; PROJ-12), `status` (evaluation status), `result` (decision result or `none`); decisions only, problems are in `ova_http_requests_total` |
  | `ova_evaluation_errors_total` | counter | `code`: one count per distinct error code of a decision |
  | `ova_evaluation_duration_seconds` | histogram | `kind`, `trust` |
  | `ova_evaluation_resolved_bytes` | histogram | none (bytes of resolved artifacts per decision) |
  | `ova_evaluation_memory_bytes` | gauge | `state`: `in_use`, `limit` (`OVA_EVALUATION_MEMORY_BYTES`) |
  | `ova_evaluation_admissions_total` | counter | `result`: `immediate`, `waited`, `refused` |
  | `ova_artifact_resolutions_total` | counter | `source`: `supplied`, `store`, `cache`, `ofc`, `mirror`, `id`; `result`: `resolved`, `not-found`, `deleted`, `other-bytes`, `too-large`, `unavailable` |
  | `ova_artifact_fetch_duration_seconds` | histogram | `source`: `ofc`, `mirror`, `id` |
  | `ova_fetch_cache_bytes` | gauge | none |
  | `ova_gateway_jwks_fetches_total` | counter | `result`: `fetched`, `failed`, `refused` |
  | `ova_gateway_jwks_age_seconds` | gauge | none; absent while no copy is cached or no gateway is configured |
  | `ova_policy_changes_total` | counter | `action`: `published`, `retired`, `generated` (a version stored by open trust); `result`: `changed`, `unchanged`, `refused`; `code` (problem code or `none`) |
  | `ova_policy_drafts_total` | counter | `result`: `drafted`, `refused`; `code` |
  | `ova_draft_fetches_total` | counter | `source`: `ofc-directory`, `jwks`; `result`: `fetched`, `status`, `too-large`, `timeout`, `connection`, `refused` |
  | `ova_open_trust_policies_total` | counter | `result`: `stored`, `reused`, `refused` (PROJ-12: what became of each open-trust build's generated policy) |
  | `ova_open_trust_issuers_total` | counter | `outcome`: `trusted`, `left_out` (the issuers considered by open-trust builds) |
  | `ova_db_pool_connections` | gauge | `state`: `active`, `idle`, `pending` |
  | `ova_db_query_duration_seconds` | histogram | `query`: `insert`, `versions`, `read`, `newest`, `version_by_digest`, `read_by_digest`, `policies`, `versions_of`, `authorized`, `retire`, `pseudonymise` |
  | `ova_definitions_supported` | gauge | none (definitions read from `OVA_DEFINITIONS_DIR`) |
  | `ova_build_info` | gauge (`1`) | `version`, `commit` |
  | `jvm_*`, `process_*` | | the standard JVM and process metrics of the Prometheus Java client, including `process_resident_memory_bytes` |

  Idle memory with metrics on stays at most 256 MiB RSS (section 2); the CI test environment measures it on a second OVA, `ova-idle`, that gets only the probes (PROJ-13, AC-22).
- **Request ids (PROJ-13):** the OVA takes `X-Request-Id` from the request when it has 1 to 128 characters of `A-Z a-z 0-9 . _ -`, otherwise it generates a UUID; it returns the id in the `X-Request-Id` response header of every answer, including problems and probes, and logs it as `requestId` on every line of the request. It forwards the id **only to the OFC** (artifact fetches at `OVA_OFC_BASE_URL` and the issuer directory of policy drafts), never to mirrors, `id` locations, issuer JWKS URLs or the gateway JWKS.
- **Heartbeat:** `/readyz` (section 4).
- **Logs and host metrics, watchdog checks, GitHub Actions probe, external HTTP check:** none in this project (`observability.enabled` `false`, `watchdog.provider` `none`, `watchdog.githubProbe.enabled` `false`, `watchdog.externalHttp` `none`); the combined deployment sets up its own. `observability.metrics` is `false` here because nothing scrapes in this project; the app metrics above exist regardless.

## 6. Secrets

No Infisical project here: the combined deployment provides the values. The OVA reads secrets from mounted files (`…_FILE`, one trailing line break ignored), never from environment variables.

| Name | Purpose |
|---|---|
| `HEALTH_TOKEN_FILE` | file with the token for `/health` |
| `OVA_DATABASE_PASSWORD_FILE` | file with the PostgreSQL password of the role `ova` |

**Settings** (not secret, environment variables):
- database: `OVA_DATABASE_URL` (JDBC URL without credentials, e.g. `jdbc:postgresql://db:5432/ova`), `OVA_DATABASE_USER`;
- gateway: `OVA_GATEWAY_ISSUER`, `OVA_GATEWAY_AUDIENCE`, `OVA_GATEWAY_JWKS_URL` (all three or none; setting only some stops the start), `OVA_GATEWAY_ROLE_CLAIM` (default `roles`), `OVA_GATEWAY_ORG_CLAIM` (default `org`), `OVA_GATEWAY_EVALUATE_ROLE` (default `ova:evaluate`), `OVA_GATEWAY_POLICY_ADMIN_ROLE` (default `ova:policy-admin`), `OVA_GATEWAY_JWKS_MAX_AGE` (default `PT1H`; an ISO 8601 duration or whole seconds, greater than zero) (PROJ-5). The JWKS URL must be `https`, or `http` for a host on `OVA_FETCH_ALLOWED_HOSTS`. The OVA refreshes the JWKS every 5 minutes and once more for an unknown `kid`, at most every 30 seconds. The problem codes of the signed-in API are listed in `off-evaluator-server/src/main/resources/problems/catalogue.json`;
- OFC and fetching (PROJ-6; a bad value stops `ova serve` with exit code `2` and names the setting):
  - `OVA_OFC_BASE_URL`: the OFC's base URL, unset for none. Artifacts are read anonymously at `<base>artifacts/sha256/<hex>`, never through `resolve` and never following a redirect; policy drafts (PROJ-8) look an issuer up at `<base>v1/issuers?issuer=<uri>` and fetch its JWKS at the issuer URI, never at a URL from an answer; request building (PROJ-11, `POST /v1/evaluations:build`) searches `<base>v1/profiles?purpose=…` and `<base>v1/reports?assetId=…&withdrawn=include&limit=1000`, every page at this base URL (at most 16 MiB per page, more than 10,000 reports stop the search), and without this setting answers `503 OFC_NOT_CONFIGURED`. A built request names each report by the `href` the OFC lists, made absolute with this base URL; so that these ids are public URLs, **the combined deployment sets the OFC's `OFC_PUBLIC_BASE_URL`** to the OFC's public address, which the OFC uses for absolute `href`s;
  - `OVA_FETCH_MIRRORS`: comma-separated base URLs of mirrors with the OFC's layout, asked in this order after the OFC; unset for none;
  - `OVA_FETCH_ID_PREFIXES`: comma-separated prefixes; an artifact's `id` that starts with one (compared as exact text) is fetched at that `id` without its fragment, after the mirrors; unset for none;
  - each of these URLs is absolute, ends in `/` (a path prefix is allowed, e.g. `https://gateway.example/ofc/`), has no user information, query or fragment, and uses `https`, or `http` only for a host on `OVA_FETCH_ALLOWED_HOSTS`; an empty list entry is an error. With none of the three set, artifacts come from supplied files and the policy store only and resolving makes no network connection;
  - `OVA_FETCH_TIMEOUT`: most time for one fetch, an ISO 8601 duration or whole seconds, greater than zero (default `PT30S`); connecting has at most 5 seconds of it;
  - `OVA_FETCH_PARALLELISM`: most fetches at the same time on one instance, a whole number greater than zero (default `64`); one evaluation runs at most 16 at a time;
  - `OVA_RESOLVE_DEADLINE`: most time to resolve the artifacts of one evaluation, an ISO 8601 duration or whole seconds, greater than zero (default `PT2M`); beyond it the evaluation ends with `RESOURCE_LIMIT`;
  - `OVA_FETCH_CACHE_BYTES`: most bytes of the in-memory artifact cache, a whole number greater than zero (default `67108864`, 64 MiB); only artifacts of at most 4 MiB from the OFC, mirrors and `id` locations are cached, shared across organisations;
  - limits: 16 MiB per artifact (fixed, off-core's limit); the total for all artifacts of one evaluation is `OVA_EVALUATION_MAX_TOTAL_BYTES` (PROJ-7, below);
  - `OVA_FETCH_ALLOWED_HOSTS` (comma-separated host names that may be fetched over `http` or at non-public addresses; it does not limit public `https` hosts), `OVA_FETCH_CA_FILE` (extra CA certificates in PEM for every `https` fetch);
- definitions and evaluation (PROJ-7; a bad value stops `ova serve` with exit code `2` and names the setting):
  - `OVA_DEFINITIONS_DIR`: folder of supported definition documents (every `*.json` directly in it, not starting with `.`), read once at start; unset for none. The combined deployment mounts the same folder on every instance and keeps it in step with the OFE's check plug-ins (the definitions they implement, plus any accepted from other assessors); a change takes a restart. A definition missing here makes the requirements that use it `UNKNOWN` with `UNSUPPORTED_DEFINITION`, never a wrong FIT. `GET /v1/definitions/supported` lists the set;
  - `OVA_EVALUATOR_ID`: absolute URI written as `evaluator.id` into every decision (default `https://open-fitness-framework.org/ova`); a combined deployment sets its own, so a decision names the deployment whose definitions decided;
  - `OVA_EVALUATION_MAX_BODY_BYTES`: largest body of `POST /v1/evaluations`, a whole number (default `67108864`, 64 MiB);
  - `OVA_EVALUATION_MAX_TOTAL_BYTES`: total of resolved artifacts per evaluation, for the resolvers and off-core alike, a whole number from `16777216` to `268435456` (default `67108864`, 64 MiB); a larger evaluation gets a `RESOURCE_LIMIT` decision. Raise it only together with the container memory and `OVA_EVALUATION_MEMORY_BYTES`;
  - `OVA_EVALUATION_MEMORY_BYTES`: bytes all running evaluations of one instance may hold, a whole number of at least `OVA_EVALUATION_MAX_TOTAL_BYTES` plus `16777216` and not below the body limit (default `83886080`, 80 MiB);
- logging and metrics (PROJ-13; a bad value stops the command with exit code `2` and names the setting):
  - `OVA_LOG_LEVEL`: `ERROR`, `WARN`, `INFO` or `DEBUG` (default `INFO`), read by every command;
  - `OVA_METRICS_ENABLED`: `true` or `false` (default `false`); with `false` the management port is never opened;
  - `OVA_METRICS_PORT`: the management port, a whole number from `1` to `65535` that differs from the API port (default `9464`); a port already in use stops `ova serve` with exit code `1`, as for the API port;
- other: `OVA_PUBLIC_BASE_URL`.

**CLI settings** (read by `ova policy draft` and `ova policy publish` on the administrator's machine or in CI, not by `ova serve`; PROJ-15): `OVA_API_URL` (the OVA's base URL, usually through the gateway), `OVA_API_TOKEN_FILE` (file with a gateway token for `ova:policy-admin`; the token itself is never passed as an option or variable), `OVA_API_CA_FILE` (extra CA certificates in PEM).

**CLI settings of `ova build-and-evaluate`** (PROJ-11; on a CI runner or an agent's machine, not by `ova serve`): the OFC is `--ofc <url>`, else `OVA_OFC_BASE_URL`, with the rules above; the fetch and resolve settings `OVA_FETCH_ALLOWED_HOSTS`, `OVA_FETCH_CA_FILE`, `OVA_FETCH_TIMEOUT`, `OVA_FETCH_PARALLELISM`, `OVA_RESOLVE_DEADLINE`, `OVA_FETCH_MIRRORS`, `OVA_FETCH_ID_PREFIXES` and `OVA_FETCH_CACHE_BYTES`; `OVA_DEFINITIONS_DIR` (when `--definitions` is not given), `OVA_EVALUATOR_ID`, `OVA_EVALUATION_MAX_TOTAL_BYTES` and `OVA_VERSION`, as for `ova serve`. No database, gateway or token. The policy is `--policy <file>`, or **`--open-trust`** (PROJ-12) with **`--policy-out <file>`**: the policy is generated from the issuers of the pinned reports (keys at each `https` issuer URI, with `OVA_FETCH_ALLOWED_HOSTS` and `OVA_FETCH_CA_FILE` as above), nothing is stored, and its exact bytes are written to the `--policy-out` file (replaced if it exists) before the evaluation; `ova evaluate --request <saved request> --policy <that file>` re-runs the decision. Exactly one of `--policy` and `--open-trust`; `--policy-out` only with `--open-trust`; a `--policy-out` path that cannot be written is exit `2` before anything is fetched. Exit codes: `0` decision, `1` build refused (the code on stderr; for `OPEN_TRUST_NO_ISSUER` every issuer with its code), `2` invalid usage, input or setting, `3` the OFC could not be reached or searched completely, `4` with `--fail-unless-fit` a result other than FIT.

The features that build them fix defaults, formats and limits, and update this list.

**Release secrets** (GitHub, not the deployment; PROJ-10): `RELEASE_APP_CLIENT_ID` and `RELEASE_APP_PRIVATE_KEY`, the GitHub App that opens the next-SNAPSHOT pull request, as repository or organisation secrets (not environment secrets), passed by name in `.github/workflows/release.yml`. No signing key or Maven Central token: nothing is published to Maven Central.

**Dependency on Infisical:** none; this project has no Infisical project and no deploy secrets (`DEPLOY_*`, `RESTIC_*`, `HC_PING_URL*` are not used here).

## 7. Feature flags

- **OpenFeature + flagd:** not set up yet (the first feature that needs a flag sets it up).
- **File:** `flags/flags.json`, per-environment differences via targeting on `environment`.

## 8. Additional requirements

| Requirement | Decision |
|---|---|
| Data location | EU: a requirement for the combined deployment (database and backups in the EU), as for the OFC |
| Availability | no target of the OVA's own; the combined deployment sets one for the whole stack. The OVA supports it by running several instances side by side (section 2) |
| Retention | decisions and requests are not stored; the API documentation says callers keep them. Policy versions and change records are kept indefinitely, so that earlier decisions stay reproducible, unless a policy administrator retired the version (PROJ-4) |
| Erasure (GDPR) | operator command that pseudonymises a person's `sub` in the change records; policy bytes and digests stay unchanged. Copies in backups disappear when the backups expire (section 3) |
| Isolation of organisations | policies are kept apart by the `org` claim; an organisation sees and pins only its own policies. A pinned trust policy is matched by its digest among the caller organisation's versions, whatever `id` the request pins (e.g. a location such as `…/3.json`, PROJ-14); a digest only another organisation holds is `not-in-store`, exactly like an unknown one |
| Customer requirements | none known for v1. Platforms that evaluate for their own customers use one organisation per customer through the gateway |
| Untrusted input (Section 13) | every fetch through one fetcher: HTTPS only, except `http` for hosts on the allowlist (inside the deployment), no redirects, size and time limits, extra CA file; off-core's limits on top |
| Resources | 1 GB memory limit and 1 vCPU per instance, idle RSS at most 256 MB, artifact bytes in flight bounded so the limit holds (section 2); the combined deployment sets the limits |
| Logs and personal data | no tokens, request bodies, report or policy content, key material, URL query strings or claim values other than `sub` in logs; no organisation or `sub` as a metric label (section 5) |
| Route to the OFC | open in the PRD and decided with the combined deployment (directly inside the deployment or through the gateway). The OVA supports both: `OVA_OFC_BASE_URL`, `OVA_FETCH_CA_FILE` and `OVA_FETCH_ALLOWED_HOSTS` (section 6) |
| Delivery | release workflow `.github/workflows/release.yml` (factory-pipelines v0.5.0 Java release component, `.factory/release.json`): image `ghcr.io/open-fitness-framework/off-evaluator` for `linux/amd64` and `linux/arm64` by digest, tagged `X.Y.Z` and `X.Y`, never `latest`; on the GitHub Release `ova-X.Y.Z.jar` with its SBOM `ova-X.Y.Z.cdx.json`, `ova-conformance-adapter-X.Y.Z.jar`, the image SBOMs and `SHA256SUMS`, with attestations; one approval on the GitHub environment `release`; fix forward, tags never moved (PROJ-10, section 10). Nothing on Maven Central |
| CI | factory-pipelines v0.5.0 `delivery.yml`, Java 21 and 25; a docs-only pull request finishes within a minute and still satisfies the required checks (PROJ-2, section 11) |

### Specification examples run (PROJ-14)

- **What it checks:** the PRD's success criteria on documented decisions. The OVA built from the pull request reproduces the six documented requests of the specification (Appendix A, the INSPIRE road network guide, the tree-vitality orthoimagery guide), both supplied (`POST /v1/evaluations` with the three example policies published to one organisation) and built (`POST /v1/evaluations:build` against the example OFC), and the two clinical-trial requests end in an evaluation error with three `UNSUPPORTED_EXTENSION` errors. Decisions are compared in every member except `id`, `evaluator`, the guides' first `limitations` line, and `request.id` (supplied) or `request` and the discovery line (built). The job summary has one row per call (14) with the JSON Pointers of every differing member; any difference fails the run.
- **Where:** workflow `examples` (`.github/workflows/examples.yml`) on pull requests that change code, on pushes to `main` and on demand; not a required check, at most 30 minutes, nothing published. The run is `.github/scripts/run-examples`, the OVA's environment `deploy/compose.examples.yml`, the comparison `off-evaluator-e2e` (`SpecificationExamplesE2eTest`, `DecisionComparison`).
- **Pins:** `.github/examples.env`: the off-catalogue tag (`v0.1.1`), its image (`ghcr.io/open-fitness-framework/off-catalogue:0.1.1`) and the off-specification commit (`6caf96d…`). Change them together: the run first checks that off-catalogue's `vendor/off-specification/SOURCE.md` names the pinned commit and otherwise stops, naming both. No example file or key is copied into this repository; gateway keys and tokens are made at run time.
- **Run it locally** (Docker with compose v2, `git`, `curl`, JDK 21; ports 8080, 18080 and 18443 free): `.github/scripts/run-examples --summary /tmp/examples.md`. `OFC_EXAMPLES_PORT` moves the example OFC to another port, `OVA_EXAMPLES_IMAGE` uses an existing OVA image instead of building one, `--keep` leaves both environments (`docker compose -p ofc-examples …`, `-p ova-examples …`) running afterwards.

## 9. Deviations from the convention

| What | Instead of the convention | Reason | Date |
|---|---|---|---|
| Secrets | no Infisical project; secrets as mounted files (`…_FILE`, including `HEALTH_TOKEN_FILE` instead of `HEALTH_TOKEN`) and `OVA_DATABASE_URL` without credentials instead of `DATABASE_URL` (`postgres` stack pack) | nothing runs here; mounted files keep secrets out of environment variables, as in the OFE and the OFC | 2026-12-08 |
| Factory tests | embedded PostgreSQL instead of PGlite (`postgres` stack pack) | Java stack; the job container has no Docker daemon | 2026-12-08 |
| Migrate command | `ova migrate` instead of the stack pack's `migrate` | one `ova` command line for all commands, as `ofc migrate` in the OFC | 2026-12-08 |
| Health check order | PROJ-3 after PROJ-6, not right after PROJ-2 | its components (`db`, `gateway-jwks`, `ofc`) only exist after PROJ-4 to PROJ-6; PROJ-2 brings the minimal endpoints CI needs | 2026-12-08 |
| Authentication | no login in the app; gateway-signed JWT | authentication, OIDC and roles live in the shared gateway of the combined deployment, as for the OFE and the OFC | 2026-12-08 |

## 10. Runbooks

- **Release** (PROJ-10; `.github/workflows/release.yml`, the factory-pipelines v0.5.0 Java release component, configured in `.factory/release.json`):
  1. **Prepare (pull request):** on a branch from `main`, run `scripts/release/prepare X.Y.Z`. It turns `## [Unreleased]` in `CHANGELOG.md` into `## [X.Y.Z] - <date>`, sets every POM to `X.Y.Z` and `project.build.outputTimestamp` to the date, and stops without changes when `[Unreleased]` is empty. Commit, open a pull request; its dry run (workflow `release`) builds and checks everything and shows the notes preview in the run summary. Merge it.
  2. **Tag the merge commit:** `git tag vX.Y.Z <merge commit> && git push origin vX.Y.Z`. Only tags `vX.Y.Z` on `main` release; any other tag stops in the first job.
  3. **Stage 1 (no secrets):** checks on Java 21 and 25 (versions in POMs and JARs, `./mvnw -B verify`, `java -jar ova-X.Y.Z.jar --version`, the adapter's `info`, byte-identical JARs in a second build), the image built once for `linux/amd64` and `linux/arm64`, tested with the E2E suite in `deploy/compose.test.yml` (`scripts/release/test-image`) and scanned by Trivy (a critical finding with a fix stops the release).
  4. **Approve:** Actions → the run → "Review deployments" → `release`. Stage 2 pushes exactly the tested image by digest (tags `X.Y.Z` and `X.Y`), creates the attestations and the GitHub Release (notes from `CHANGELOG.md`, image digest, verify commands with `--signer-repo thorsten-reitz/factory-pipelines`, `SHA256SUMS`) and opens the next-SNAPSHOT pull request with the GitHub App.
  5. **Merge the next-SNAPSHOT pull request** once its checks are green.
  - **Rehearsal:** a tag `vX.Y.Z-rc.N` runs the same path; the image goes only to `ghcr.io/open-fitness-framework/off-evaluator-rehearsal`, the GitHub Release is a pre-release, the SNAPSHOT change is computed but not pushed. Run one before the first release and after larger changes to the release.
  - **A step fails before the approval** (a check, the image test, Trivy): nothing is published. Fix it on `main` and release the next patch version (fix forward).
  - **A step fails after the approval:** fix the cause (e.g. a missing secret), then "Re-run failed jobs" in the same run while its artifacts live (7 days) and approve again; never "Re-run all jobs" (it would build a new image with another digest). Artifacts expired or the fault is in the component: release the next patch version (or the next `-rc.N` for a rehearsal).
  - **Never** move or delete a tag, and never push an image by hand.
- **Erasure of a `sub`** (GDPR request, PROJ-4): `ova pseudonymise --sub <sub>` replaces the `sub` in every change record of every organisation by one new pseudonym `erased:<uuid>`. Policy bytes, digests and retired state do not change; the OVA keeps no mapping from the pseudonym to the `sub`.
  1. Get the exact `sub` from the gateway's identity provider (compared exactly, case-sensitive). Never paste it into tickets or chat logs; pass it only to the command.
  2. Run the command once, from the image or the runnable JAR, with the same settings as `ova migrate` (`OVA_DATABASE_URL`, `OVA_DATABASE_USER`, `OVA_DATABASE_PASSWORD_FILE`), e.g. `docker run --rm -e OVA_DATABASE_URL=… -e OVA_DATABASE_USER=… -e OVA_DATABASE_PASSWORD_FILE=/run/secrets/ova-db-password -v …:/run/secrets/ova-db-password:ro ghcr.io/open-fitness-framework/off-evaluator:X.Y.Z pseudonymise --sub <sub>` or `java -jar ova-X.Y.Z.jar pseudonymise --sub <sub>`. `--json` prints `{"pseudonym": …, "recordsChanged": …, "organisations": …}`.
  3. Read the result: exit `0` with the pseudonym and the numbers of change records and organisations, or "nothing changed" if no record carries the `sub` (also on a second run); exit `2`: the `sub` is empty, longer than 255 characters or starts with `erased:`, or a setting is missing, and the database was not contacted; exit `1`: the database is unreachable or the statement failed, nothing changed, run it again. Neither output nor log line contains the `sub`.
  4. Answer the request with the date and the counts (not the pseudonym). Copies of the `sub` in backups disappear when the backups expire (section 3). If the person acts again later, new change records carry their `sub` again; the earlier records keep the pseudonym.
- **Deploy, rollback, restore, incident:** runbooks of the combined deployment.

## 11. One-time steps (human)

- [x] GitHub Actions allowed in the repo, GHCR not blocked (for PROJ-2)
- [x] After PROJ-2's first run: `delivery / Checks, Image, Test-Umgebung` and `delivery / Checks (Java 25)` added as required checks in the repository's ruleset
- [ ] The combined deployment has taken over state (section 3), health components (4), secret names and settings (6) and resources (2)

After the merge of the release (PROJ-10), in this order:
- [ ] "Run workflow" for `release` on `main` with `dry-run` off: the run stops in its first job ("Modus und Tag") before anything is built, because it is not for a tag `vX.Y.Z`.
- [ ] Rehearsal: `git tag v0.1.0-rc.1 <commit on main> && git push origin v0.1.0-rc.1`, approve on `release`. Check: the image is under `ghcr.io/open-fitness-framework/off-evaluator-rehearsal` for `linux/amd64` and `linux/arm64`; a pre-release GitHub Release `v0.1.0-rc.1` has `ova-0.1.0-rc.1.jar`, `ova-conformance-adapter-0.1.0-rc.1.jar`, the SBOMs and `SHA256SUMS`; `gh attestation verify` (commands in its notes, with `--signer-repo thorsten-reitz/factory-pipelines`) succeeds for the image and both JARs; the run summary shows the computed SNAPSHOT change. If it fails after the approval: fix, then "Re-run failed jobs" or tag `v0.1.0-rc.2`; never move `v0.1.0-rc.1`.
- [ ] First release: `scripts/release/prepare 0.1.0` on a branch, pull request (its dry run green), merge, `git tag v0.1.0 <merge commit> && git push origin v0.1.0`, approve. Check: it publishes in one run (the image `0.1.0` and `0.1`, the GitHub Release `v0.1.0` with its files and `SHA256SUMS`).
- [ ] After it: make the GHCR package `off-evaluator` public (Organisation → Packages → Package settings), merge the next-SNAPSHOT pull request (`0.1.1-SNAPSHOT`) once its checks are green, and pull `ghcr.io/open-fitness-framework/off-evaluator:0.1.0` anonymously (`docker logout ghcr.io`) for both platforms (`--platform linux/amd64`, `--platform linux/arm64`).

## 12. Check by the factory

**Date:** 2026-12-08 (PROJ-1, issue #2)

**Result:** no contradiction and no open decision found. The operating mode "delivered, not deployed" is confirmed by the briefing (sections 4 and 5), the PRD (Hosting, Non-goals) and `docs/stack.md`; no requirement needs this project to run the OVA itself, so there is no question on the operating mode. Gaps closed in this document: the external dependencies without a health component (section 4), the template items not stated yet (provisioning, tier reason, capacity, image platforms and ports, restore test, staging data, watchdog switches, dependency on Infisical) and five operational requirements that had no row in section 8 (resources, logs and personal data, route to the OFC, delivery, CI). `.factory/delivery.json` agrees with this document and stays unchanged. The repository only contains the skeleton (Maven modules without code): the check was made against the briefing, the PRD, `docs/stack.md`, the platform specs and the skeleton; there was no app code yet.

**Checked items:**
- **State:** the policy store in PostgreSQL (database `ova`) is the only state; caches are in memory, no volumes, no upload or key directories, no queues. Listed in section 3 with "back up: yes" for the combined deployment; `state` in `.factory/delivery.json` stays empty.
- **Dependencies:** PostgreSQL (`db`), the gateway JWKS (`gateway-jwks`) and the OFC (`ofc`) are in `health.components`; configured HTTPS locations, issuer JWKS URLs, the gateway itself and build-time services are listed in section 4 as not checked, with a reason.
- **Requirements:** every operational requirement of the briefing and the PRD (data location, availability, retention, erasure, isolation, customer requirements, untrusted input, resources, logs, route to the OFC, delivery, CI) has a decision in section 8.
- **Operating mode and tier:** delivered, not deployed; only `test` under `environments`; `tier` `compose` only because the schema requires it; `backup`, `observability` and `watchdog` off, matching sections 3 and 5.
- **Secrets:** only file-based secrets (`HEALTH_TOKEN_FILE`, `OVA_DATABASE_PASSWORD_FILE`), names only; no Infisical project here. No secret value found in the repository (`.env` files are ignored by `.gitignore`).
- **Pipelines version:** caller workflow and the `delivery-config` schema in `.factory/setup.json` both on factory-pipelines v0.5.0; `.factory/delivery.json` is valid against that schema.
