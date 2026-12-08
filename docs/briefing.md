# Briefing: OFF Evaluator (`off-evaluator`, OVA)

**Status:** draft for `/init`, reviewed on 2026-12-08 against the sibling repositories (section 1) · **Specification:** [Open Fitness Framework (OFF) 0.3 draft](https://github.com/open-fitness-framework/off-specification/blob/main/spec/0.3/open-fitness-framework-spec.md) · **Builds on:** [`off-core`](https://github.com/open-fitness-framework/off-core)

## 1 Context

The Open Fitness Framework (OFF) lets a consumer decide whether a data asset snapshot is fit for a declared purpose. It does so by evaluating signed fitness reports against a fitness profile, under the consumer's own trust policy, at an explicit evaluation time. The outcome is a fitness decision (FIT, NOT_FIT or NOT_ASSESSABLE) with a trace of which evidence was accepted or excluded and why (Sections 10, 11).

The reference implementation has three components on top of the shared library `off-core`:

| Component | Spec roles | Purpose |
| --- | --- | --- |
| OFF Engine (OFE) | Assessor, report issuer; snapshot binding | Runs fitness checks and issues signed reports. |
| OFF Catalogue (OFC) | Repository, discovery; profile and definition publication | Makes reports, profiles and definitions findable and retrievable. |
| **OFF Evaluator (OVA)**, this project | Evaluator; trust policy store; request building | Builds evaluation requests and produces fitness decisions. |

The deterministic evaluation procedure is implemented in `off-core`. `Evaluator.create(resolver, authorizedPolicies, supportedDefinitions, limits, identity)` gives a configured evaluator. `evaluate(requestRef, decisionId, decidedAt)` resolves the request and everything it pins through the resolver and returns the `FitnessDecision`. off-core has no network access, no clock, no discovery and no plug-in loading: these are the OVA's work. The OVA is the service and tool around the evaluator: it manages trust policies, gathers and pins the inputs, configures and calls the evaluator and returns the result.

State of the sibling repositories on 2026-12-08, as far as the OVA uses them:

| Repository | State | What the OVA takes from it |
| --- | --- | --- |
| `off-core` | 0.1.0 on Maven Central; fixes since then not yet released | evaluator, models and validation, JCS and digests, resolver interface, `RequestAssembler`, ES256 verification |
| `off-catalogue` (OFC) | 0.1.1 released; PROJ-1 to PROJ-16 done | discovery and byte API; an example environment holding the specification's worked examples, built for the OVA's tests and demos (OFC PROJ-11); conventions for gateway authentication, health, logs, metrics and release |
| `off-engine` (OFE) | 0.1.0 released; PROJ-1 to PROJ-19 and PROJ-21 done | gateway authentication (PROJ-13); the attribute-completeness definition plug-in and the plug-in format (PROJ-6, PROJ-19, PROJ-21); retrieval controls (PROJ-12, PROJ-17) |
| `off-gateway` | briefing only | token contract (3.2, 3.3), routing (3.4), roles (3.5), metering (3.7) |
| `off-conformance` | 0.3.0.dev1 released | the evaluator class `core-evaluator` and adapter protocol v1 |
| `off-specification` | 0.3 draft; guides and examples with exact bytes on `main` | normative text and the scenarios of section 6 |
| `off-design` | design system of the OFF web interface | the words for roles and trust lists ("Assessors you trust") |
| `off-checks-inspire-tn` | in development, not released | four definitions the OVA should support |

In wetransform's shared deployment, one OVA serves all organisations behind the OFF gateway (`off-gateway`), which authenticates callers (section 3.6). Like the OFE and the OFC, this project does not deploy the OVA. It delivers an image and a runnable JAR, with everything the application itself must provide: health endpoints, logs and metrics. Environments, hosts, secrets, backups, the gateway and monitoring belong to the combined OFE + OFC + OVA deployment, its own project, which is not yet set up. Private stacks and the free self-hosted light setup (`off-deploy-light`) run their own OVA.

## 2 Users

- **Agents** that need a fit-for-purpose decision before using a data asset, for example to select training data or to decide whether to submit or list a dataset.
- **Data consumers and their applications**, as a service or in CI pipelines.
- **Platforms** (e.g. EUDR compliance platforms) that evaluate for their own customers and manage a trust policy per customer through the API.
- **Policy owners**, who maintain their organisation's trust policies.
- **The OFF web interface** (`off-ui`, designed in `off-design`), through which people run evaluations and manage their organisation's trust policies ("Assessors you trust").

## 3 Responsibilities and scope of the first version

The first version implements the OFF core and no extensions (Section 2.2). A profile, policy or request that declares an extension yields an evaluation error with UNSUPPORTED_EXTENSION. A report that declares one is excluded with UNSUPPORTED_EXTENSION.

### 3.1 Trust policy store (Section 8.2)

- **Versioned policies:** the OVA keeps each organisation's trust policies as versioned, immutable snapshots, each identified by id + digest. Every version is a valid `TrustPolicy` with its own `version` member.
- **Per organisation:** policies are kept apart by the organisation in the caller's token (`org`, 3.6). An organisation sees and pins only its own policies. A request that pins another organisation's policy, or a policy not in the store, is an evaluation error. off-core and off-conformance use POLICY_UNAVAILABLE for it; the specification does not yet name the code (off-specification#35). In off-core terms, the organisation's stored versions are the evaluator's `authorizedPolicies`, and the store is one of its resolvers.
- **Admin-only changes:** only policy administrators (`ova:policy-admin`) may add a new version. Each change records who made it (the caller's `sub`, a person or a machine) and when.
- **Change records outside the policy:** who and when are metadata of the store, never members of the `TrustPolicy`. Section 4.1 allows no undefined members, and a change record must never change a digest.
- **Erasure:** an operator command pseudonymises a person's `sub` in the change records, like the OFC's `ofc publisher pseudonymise`. Policy bytes and digests stay unchanged. The gateway briefing (3.5) assigns a person's erasure to "the OVA's policy records".
- **Storage:** the policy store is the OVA's persistent state. Which storage is open (section 8). The combined deployment backs it up.
- **Independent authorisation:** "The application MUST authorize the pinned policy independently of report content" (8.2). Policies are never taken from the OFC, from reports or from request content. A request can only pin a policy that is in the store.
- **Updates and key removal** create a new version. Old versions stay available so that earlier decisions can be reproduced; this is the OVA's own choice, consistent with 8.2.
- **Building policies:**
  - a draft from issuer keys, imported from a JWKS URL or from the OFC's issuer directory (`GET /v1/issuers`, with `jwksUrl` and key ids). Only EC P-256 keys can enter a policy (`ES256`, 8.2); other keys are dropped with a note in the draft. An administrator chooses each issuer's `allowedDefinitions`, at least one;
  - validation of the policy with `off-core`;
  - a diff against the previous version before an administrator publishes it.

  The OVA never trusts a key automatically because it was fetched or listed.

### 3.2 Evaluating supplied requests (Sections 9, 10)

- **Input:** a complete `EvaluationRequest` with every pinned artifact either supplied with the call or resolvable.
- **Resolvers,** in a fixed order: the call's supplied files, the policy store, the OFC, then configured HTTPS locations. In off-core the first resolver that finds an artifact decides. Digests and sizes are always verified (`VerifiedResolution`).
  - **The OFC:** reports, profiles and evidence are fetched by digest (`GET /artifacts/sha256/<hex>`); definitions by id + digest (`GET /v1/artifacts/resolve`, which answers with a same-origin `308`). The specification's examples refer to reports and profiles by location ids that the OFC does not hold, so they must be fetched by digest (OFC README). Byte URLs are built from the configured base URL (`OVA_OFC_BASE_URL`, `OVA_OFC_CA_FILE`, like the OFE's `OFE_OFC_*`), not from links in responses. Bytes never change, so they may be cached by digest.
  - **Unavailable artifacts:** a resolver that cannot fetch an artifact reports it as missing instead of failing. An unavailable report is excluded with REPORT_UNAVAILABLE; an unavailable profile or policy is an evaluation error (10.1). An OFC answer `410 ARTIFACT_DELETED` (legal deletion, OFC PROJ-12) is noted as such in the evaluation record.
- **Retrieval** follows Section 13. off-core does no network access, so the OVA enforces all controls itself:
  - scheme (HTTPS only) and destination (host allowlist `OVA_FETCH_ALLOWED_HOSTS`, an extra CA file);
  - redirects: none, except the OFC's same-origin `308`;
  - size and timeout limits.

  These follow the rules the OFE (PROJ-12, PROJ-17) and the OFC (`OFC_FETCH_*`) already implement. All fetched content is untrusted input. off-core's limits apply on top: 16 MiB per artifact, 10,000 `reportResources` and 256 MiB in all (`EvaluationLimits`).
- **Evaluation:** per organisation, an off-core `Evaluator` with the resolvers, the organisation's policy versions as `authorizedPolicies`, the supported definitions and the OVA's identity (`evaluator.id`, `version`).
- **Declared definition support (7.1):** a definition is supported with a plug-in, or generic only from its verified definition bytes (off-core `SupportedDefinitions`). Which plug-ins ship and how they are loaded is open (section 8). `GET /v1/definitions/supported` lists each definition by id + digest and says whether a plug-in supports it. This lets callers tell UNSUPPORTED_DEFINITION apart from missing evidence.

### 3.3 Request building (outside the core)

- **Given** a subject binding, a profile (by id + digest, or a purpose to look up), a policy from the store and an evaluation time (default: now), the OVA builds the request itself. It discovers inputs the way the OFC documents (OFC README, PROJ-11):
  1. **Profile:** by id + digest, or by purpose with `GET /v1/profiles?purpose=…`. The OFC lists every version and has no "latest". When more than one version matches, the OVA does not choose (section 8).
  2. **Reports:** all pages of `GET /v1/reports?assetId=…&withdrawn=include` (at most 1000 per page). It keeps those whose `validFrom` is at or before `evaluatedAt`. Optionally it also queries other configured sources. The search is by asset, not by snapshot: the documented INSPIRE request also pins reports about an earlier snapshot, which a snapshot search does not return.
  3. **Pinning:** it fetches the reports by digest and pins their exact bytes in `reportResources`. Entries with the same id have the same digest (Section 9).
  4. **Assembly:** it assembles the request with off-core's `RequestAssembler` and evaluates it as in [Section 3.2](#32-evaluating-supplied-requests-sections-9-10).
- **No filtering:** all reports found are pinned, including negative, withdrawn and equivocating ones. A withdrawal is not a revocation (OFC PROJ-12), and the builder never filters by result (5.3). More reports than off-core's limit is a RESOURCE_LIMIT error, never a partial set.
- **Stated discovery scope:** the decision's `limitations` say which sources were searched, with which filters and time cut, instead of "submitted-only evidence set". An evaluator that discovered nothing must not imply an exhaustive search (Section 11). **This needs a change in off-core:** its evaluator always writes "Submitted-only evidence set; no discovery was performed." as the first line (off-core PROJ-10, AC-24). An off-core feature that lets the caller state the evidence set, and a release that contains it, are prerequisites of request building.
- **Returned request:** the built request is returned with the decision, so that the caller can re-run exactly the same evaluation later.
- **Access to the OFC:** reads need no token. Through the gateway they are anonymous and rate-limited (gateway briefing 3.4). Whether the OVA reaches the OFC directly is decided with the combined deployment.

### 3.4 Results and retention (Section 11)

- **The OVA returns the decision and keeps nothing.** Each call returns, in one response:
  - the `FitnessDecision`;
  - the pinned `EvaluationRequest`;
  - the **evaluation record**, which accounts for every input report as accepted, excluded, duplicate or irrelevant, as Section 11 requires.
- **Evaluation record:** neither the specification nor off-core defines a format for it, so the OVA defines one. It draws on off-core's per-report inventory (`EvaluationPreparation`: applicable, excluded, duplicate, quarantined) and on the decision's traces. The record and the request sit beside the decision, never inside it (Section 4.1).
- **Decision `id` and `decidedAt`** are inputs of off-core's `evaluate`, and `decidedAt` must not precede `evaluatedAt` (Section 11). How the service sets them is open (section 8).
- **Retention** is the caller's responsibility, and the documentation says so. Nothing is stored, so there are no decision histories in the first version. A caller who wants to reproduce a decision keeps the pinned bytes: an artifact deleted from the OFC for a legal reason answers `410` and cannot be fetched again.
- **Decision signing** (Section 11, MAY) is out of scope for the first version.

### 3.5 Interfaces

- **HTTP API**, with resource paths under `/v1/` like the OFE and the OFC, and a hand-written OpenAPI 3.1 description at `/openapi.json`:
  - `POST /v1/evaluations` for supplied requests;
  - `POST /v1/evaluations:build` for request building;
  - `GET /v1/definitions/supported`;
  - policy store administration, with the role `ova:policy-admin` (3.6).

  The gateway briefing (3.7) still meters `POST /evaluations` and `POST /evaluations:build` without the prefix and needs the same change.
- **CLI with the same functions:** `evaluate`, `build-and-evaluate`, `policy` (import, validate, diff, publish), plus the operator command for erasure (3.1).
- **Conformance adapter:** the CLI also implements off-conformance's adapter protocol v1 for the class `core-evaluator`:
  - commands `info --out` and `evaluate --case <dir> --out`;
  - empty stdout, no network, exit codes 0, 2 and 3;
  - its own entry point, because its `evaluate --case` differs from the OVA's own `evaluate`. off-core's `off-conformance-adapter` is the model;
  - the case's `authorizedTrustPolicies` stand in for the policy store, and `decidedAt` equals `evaluatedAt`.
- **Callers:** both the API and the CLI are suitable for agents and CI pipelines.
- **Delivery,** released like the OFE (PROJ-16) and the OFC (PROJ-14), with the lessons of 3.8:
  - the image `ghcr.io/open-fitness-framework/off-evaluator` for `linux/amd64` and `linux/arm64`, tagged `X.Y.Z` and `X.Y`, never `latest`;
  - the runnable JAR and `SHA256SUMS` on the GitHub Release;
  - one tag and one approval in the GitHub environment `release`.

### 3.6 Authentication and tenancy

- **No login of its own:** like the OFE (its PROJ-13) and the OFC (its PROJ-5), the OVA trusts the short-lived JWT of the OFF gateway and checks it against the gateway's JWKS. The contract is in the `off-gateway` briefing (3.2, 3.3). In the light setup, tokens come from light's token tool.
- **Settings,** named like the siblings' settings:
  - `OVA_GATEWAY_ISSUER`, `OVA_GATEWAY_AUDIENCE` and `OVA_GATEWAY_JWKS_URL`, all three or none; setting only some of them stops the start;
  - `OVA_GATEWAY_ROLE_CLAIM` (default `roles`) and `OVA_GATEWAY_ORG_CLAIM` (default `org`);
  - `OVA_GATEWAY_JWKS_MAX_AGE`, and `OVA_PUBLIC_BASE_URL`.

  The two role values default to `ova:evaluate` and `ova:policy-admin`. Unlike the OFE and the OFC, which read one role and no `org`, the OVA reads two roles and `org`.
- **Token rules,** as in the OFE and the OFC:
  - compact JWS, `ES256` or `RS256` (at least 2048 bits), with a `kid`;
  - header only `alg`, `kid` and `typ`, at most 8 KiB;
  - `exp` required, `nbf` optional, 60 s clock skew.

  The JWKS comes over HTTPS and is at most 256 KiB. It is refreshed every 5 minutes, and at most once per 30 seconds for an unknown `kid`.
- **Claims it reads:** `sub` (the person or machine; opaque, 1 to 255 characters), `org` (the organisation's id, required) and the role claim; nothing else. The role claim may be an array or a space-separated string (gateway briefing 3.2). The OFC matches only a single string or an array element, so the OVA must not copy its matching.
- **Roles:** `ova:evaluate` for `POST /v1/evaluations` and `POST /v1/evaluations:build`; `ova:policy-admin` for policy administration.
- **Refusals,** as in the siblings:
  - one `401` with `WWW-Authenticate: Bearer` for every token failure; the reason goes only to the log;
  - `403` for a token without the role;
  - `503 GATEWAY_JWKS_UNAVAILABLE` with `Retry-After` until the JWKS has been fetched.
- **Only roles are checked:** step-up sign-in for people, and which machine accounts may administer policies (paid plans, granted explicitly), are the gateway's decisions. Plans, quotas and metering never reach the OVA; the gateway bills an evaluation answered with `200` (gateway briefing 3.7).
- **Public without sign-in:** the OpenAPI document, `/livez` and `/readyz`. `/health` needs its own token (3.7), and `/metrics` is on a management port that the gateway never exposes.
- **`X-Request-Id`:** set by the gateway. The OVA logs it, returns it and passes it on to the OFC.

### 3.7 Health and observability

The OVA follows the OFE (PROJ-3, PROJ-15) and the OFC (PROJ-3, PROJ-13):

- **Health:** `/livez`, and `/readyz` with the critical components only. `/health` needs the token from `HEALTH_TOKEN_FILE`; a `HEALTH_TOKEN` variable stops the start. Components: the policy store (critical), `gateway-jwks` and `ofc` (not critical).
- **Logs:** JSON lines on stdout (`ts`, `level`, `event`, `requestId`) from an event catalogue that a test enforces, set with `OVA_LOG_LEVEL`. No claim value except `sub`, and never report or policy content.
- **Metrics:** Prometheus on management port 9464, off by default (`OVA_METRICS_ENABLED`, `OVA_METRICS_PORT`). No organisation or `sub` as a label.
- **Secrets** come as mounted files (`…_FILE`).

### 3.8 CI and release

These are the lessons of off-core, off-engine and off-catalogue up to 2026-12-08. factory-pipelines v0.4.0 (released 2026-12-08) builds most of them into its shared workflows. The OVA uses those workflows and writes no CI or release logic of its own.

- **CI from PROJ-2 on,** through `delivery.yml` of factory-pipelines v0.4.0:
  - **Skipped work:** the job "Checks, Image, Test-Umgebung" leaves out checks, image and test environment when a change touches only documentation (by default `docs/**`, `features/**` and `*.md`; a file moved into `docs/` counts as code). It leaves out checks and test environment when the same code state has already passed (a fingerprint over all files except documentation), for example on `main` after merging a pull request whose last run passed with no other code reaching `main` in between, or in a pull request rebased onto the runner's status commit. The job still reports success, so it can stay a required check. No `paths-ignore`, no docs-only script of the OVA's own.
  - **No test reads `docs/` or `features/`.** The OFE and the OFC check an event catalogue in `docs/operations.md`, so a docs-only change there skips the test that checks it. The OVA keeps such catalogues in resources and needs no `docs.except` in `.factory/setup.json`.
  - **JDK 21 and 25:** `java_versions: "21 25"` in the caller workflow. Java 21 (`.java-version`) runs in the main job, and 25 in a job of its own with the checks only. No own `ci.yml`. `delivery / Checks, Image, Test-Umgebung` and `delivery / Checks (Java 25)` are required checks in the repository's ruleset from the first CI pull request on.
  - **Maven:** factory-pipelines brings the cache with `restore-keys` (including `~/.m2/wrapper`), retries against Maven Central's `429` and retries for the wrapper's download. The OVA keeps retries in `.mvn/maven.config` for the factory, and `.mvn/wgetrc` for the wrapper's download in the Dockerfile.
  - **Runs:** the caller workflow keeps the template's `concurrency` (a new push cancels a pull request's running checks) and `actions: read`. Every job has a timeout.
  - **Checks:** `.factory/setup.json` runs `format` and `verify`, plus the platform checks. Separate `lint` and `test` checks run the test suite a second time, as in off-core and off-catalogue.
- **Time in tests:** time-dependent code takes a `Clock`, and tests use a fixed one. The OFC's test of the 60-second token tolerance failed at random in a release dry run.
- **Release** (feature 7 in section 7), specified right after the API and the CLI, not as the last feature:
  - **Targets** as in 3.5: image on GHCR, runnable JAR and `SHA256SUMS` on the GitHub Release. Maven Central only if other tools embed the OVA (section 8).
  - **Component:** the Java release component of factory-pipelines v0.4.0: `.github/workflows/release.yml` from `templates/java-release.yml`, `.factory/release.json`, set up as in its `java-release/README.md`. No release scripts in the repository. off-catalogue releases with it since off-catalogue#67.
  - **What it brings from off-catalogue's first release,** where the tag `v0.1.0` failed twice in the publish job and 0.1.1 was the first complete release: results through `$GITHUB_OUTPUT` and annotations on stderr, skopeo for the registry, only a real `404` meaning "not published" (any other failed read stops the run), the `release` environment checked in the first job, secrets, signing key and registry access checked right after approval and before anything is published, and the next-SNAPSHOT pull request opened with a GitHub App token so that its CI starts.
  - **Set up once** (human prerequisites of feature 7): the `release` environment with a required reviewer and only tags `v*`, a tag ruleset with no bypass, and the GitHub App's secrets. Without Maven Central, no signing key and no Central Portal token.
  - **Publish rehearsal:** before the first real tag, the whole publish path runs once on `v0.1.0-rc.1`, to the separate image name set in `image.rehearsal` of `.factory/release.json`. The acceptance criteria that could otherwise only be checked after the release are checked there.
  - **Fix forward:** a release that fails before approval or in the component is fixed in the next patch version. Tags are never moved or deleted.
  - **After the first release:** the GHCR package is made public, and `docs/operations.md` records every manual step of the release.
- **Performance gate:** none in the first version. If one is added, it measures on a database at rest after a warm-up, as the OFC does (its PROJ-10, AC-21).

## 4 Out of scope for the first version

- Extensions E1 to E5. E4 (credential status, `statusChecks` in decisions) and E2 (retrieval of supporting evidence) come first, then E1, E3 and E5.
- Storing decisions or requests, and decision signing.
- Scheduling, monitoring and automatic re-evaluation when new evidence, status changes or policy versions appear (Section 12).
- Ordering assessments from the OFE when evidence is missing. An agent may do this using the decision.
- Selecting a profile from natural-language purposes. Agents may do this, but the OVA requires an exact profile or purpose id. "Natural-language inference MUST NOT substitute for a missing assertion" (Section 2).
- Deployment: environments, hosts, secrets, backups and monitoring belong to the combined deployment (section 1).
- Personal trust lists, and lists that update automatically from the catalogue (`off-design`, `system/8-trust.md`), unless `/init` decides otherwise (section 8).

## 5 Constraints

- **Stack,** as in the OFE and the OFC (to be confirmed at `/init`):
  - Java 21, set in `.java-version` and `maven.compiler.release`, with CI also on 25;
  - Maven Wrapper, multi-module;
  - Javalin 7, Jackson 3 and picocli;
  - JUnit, AssertJ, Spotless, and Error Prone with NullAway;
  - groupId `org.open-fitness-framework`, base package `org.openfitnessframework.off.evaluator`.
- **off-core:** released versions from Maven Central only, as in the OFE and the OFC. 0.1.0 is the latest release, and the OVA needs a later one. That release must contain the fixes made since 0.1.0 (the closed reason-code list of Section 11, one digest per `reportResources` id) and the discovery-scope change of 3.3.
- **Determinism:** for a given request, policy and configuration (supported definitions and plug-ins), the result, requirement results, traces, errors and limitations are the same on every run and every machine. The OVA adds no clock to evaluation: `evaluatedAt` is explicit in every request, and the builder only sets it from the clock if the caller omits it. Decision `id` and `decidedAt` are set per call (3.4).
- **Data protection:** the OVA does not process data assets, only reports, profiles and policies. Policy administrators are recorded with policy changes by their pseudonymous `sub`; the mapping to a person stays with the gateway. A `sub` can be pseudonymised on request (3.1).
- **Factory runtime:**
  - The Software Factory image ships Node and Python only. A `.factory/Dockerfile` adds `openjdk-21-jdk-headless` on `software-factory-job:latest`, as in the OFE and the OFC.
  - Factory jobs have no Docker daemon, so factory tests run in process: embedded PostgreSQL if the store uses PostgreSQL, and a stub OFC serving the specification's examples.
  - The OFC example environment (`deploy/compose.examples.yml` of off-catalogue v0.1.1) runs only in CI.
- **Pipelines:** factory-pipelines v0.4.0, for skipped work, the JDK jobs and the release component (3.8). The OFC is on v0.4.0, the OFE still on v0.3.2. If `/init` still pins an older version, the OVA takes v0.4.0 anyway: caller workflow, the `delivery-config` schema URL and the templates.
- **CI and release:** as in 3.8.
- **Operations,** as in the OFE and the OFC:
  - only the `test` environment;
  - platform specs PROJ-1 to PROJ-3 only; PROJ-4 to PROJ-7 belong to the combined deployment;
  - the state (the policy store) is described in `docs/operations.md`, so that the combined deployment can back it up.
- **License:** Apache-2.0, as all OFF code repositories.

## 6 Success criteria

- **Documented decisions:** the OVA covers the core-only examples of the specification, at a pinned commit of `off-specification` `main`, six documented requests in all:
  - Appendix A (FIT);
  - tree-vitality orthoimagery (NOT_ASSESSABLE, NOT_FIT, FIT);
  - INSPIRE road network (NOT_FIT, FIT).

  It reproduces every documented decision both from supplied requests and through the request builder against the OFC example environment. "Reproduces" means the same result, requirement results, traces and errors. `id`, `evaluator`, `decidedAt` and, for built requests, the discovery line of `limitations` differ by design.
- The clinical-trial submission guide (E1, E2, E4) gives an evaluation error with UNSUPPORTED_EXTENSION.
- The OVA passes the `off-conformance` class `core-evaluator` (release 0.3.0.dev1, adapter protocol v1) through its CLI. Disputed cases (e.g. `evaluator-policy-not-authorized-001`, off-specification#35) are named in the QA report.
- A request that pins a policy not in the store is an evaluation error (POLICY_UNAVAILABLE, as in off-core). A policy can never be supplied through report or catalogue content.
- The request builder pins negative and withdrawn reports and states its discovery scope in `limitations`.
- A token without `ova:policy-admin` cannot add a policy version, and no organisation can see or pin another organisation's policy.
- Pseudonymising a `sub` changes no policy digest.
- A pull request that changes only documentation finishes CI within a minute and still satisfies the required checks. The push to `main` after merging a pull request whose last run passed, with no other code merged in between, skips the checks.
- The first release (0.1.0) publishes from its tag in one run, after a successful publish rehearsal (3.8).

## 7 Candidate feature map

Product features follow the platform specs PROJ-1 to PROJ-3. PROJ-2 sets up CI as in 3.8.

| # | Feature | Depends on |
| --- | --- | --- |
| 1 | Trust policy store: storage, versions per organisation, administrators and change records, erasure, validation, JWKS and issuer-directory import, diff | off-core |
| 2 | Resolvers: supplied files, policy store, OFC by digest, configured HTTPS with Section 13 controls | off-core |
| 3 | Evaluation of supplied requests: definition support and plug-ins, supported-definition listing, evaluation record | 1, 2 |
| 4 | Request building through OFC discovery | 2, 3, the off-core change of 3.3 |
| 5 | HTTP API with gateway authentication (3.6) | 3, 4 |
| 6 | CLI and conformance adapter | 3, 4 |
| 7 | Release through the factory-pipelines release component: image and runnable JAR, with publish rehearsal (3.8) | 5, 6 |
| 8 | Logs and metrics (3.7) | 5 |
| 9 | Specification examples end to end against the OFC example environment | 4, 5 |

Feature 7 is specified as soon as 5 and 6 are, so that the release path is tested long before the first real tag.

## 8 Open questions for `/init`

- **Storage of the policy store.** Recommended: PostgreSQL with Flyway, like the OFC; the combined deployment runs PostgreSQL anyway. Tests use embedded PostgreSQL. The alternative is files, which would suit the light setup.
- **Definition plug-ins: which ship and how they load.** off-core loads none.
  - Recommended:
    - load plug-in JARs in the OFE's format (`META-INF/ofe/plugin-manifest.json` with `definitionPlugin` per definition), under a SHA-256 allowlist like the OFE's PROJ-21;
    - ship the OFE's attribute-completeness plug-in, which Appendix A and its conformance case need;
    - support generic only: the OFE's schema conformity and the four definitions of `off-checks-inspire-tn`.
  - Alternative: depend on `off-engine-core` and `off-engine-checks` and reuse their `CheckRegistry`. This brings their dependencies into the OVA.
- **Whether `GET /v1/definitions/supported` is public.** The gateway currently routes it with the signed-in OVA API.
- **HTTP status of an evaluation error.** Recommended: `200` with the decision, because evaluation errors are results (Section 10.1). `4xx` only for calls the OVA cannot read as a request. The gateway bills every `200`.
- **Decision `id` and `decidedAt` in the service.** Recommended: `decidedAt` from the clock unless the caller sets it, and `id` a `urn:uuid:`. In conformance mode, `decidedAt` equals `evaluatedAt`.
- **A purpose with several profile versions.** Recommended: an error that lists the versions, so the caller pins one.
- **Trust lists in `off-design`.** `system/8-trust.md` describes three things this briefing rules out:
  - personal lists;
  - "wide" lists that the catalogue updates automatically;
  - keys that always come from the catalogue's assessor record.

  This briefing keeps policies per organisation, changed only by policy administrators and never taken from the OFC. Recommended: the first version stays as described here, with the issuer directory as a source for drafts. Then either `off-design` is aligned, or personal and automatic lists become later features.
- **The off-core change for request building (3.3):** who specifies it in off-core, and when it is released.
- **Route to the OFC** (`OVA_OFC_BASE_URL`): directly inside the deployment or through the gateway. Decided with the combined deployment.
- **Maven Central.** Recommended: no, as for the OFC. The OVA is a service and a CLI, so image and JAR suffice. Publish modules only if another tool is to embed the OVA. Maven Central needs signing keys, the Central Portal token and a second publish path.
