# Product Requirements Document

> Created with `/init` on 2026-12-08 from [`docs/briefing.md`](briefing.md). Specification: [Open Fitness Framework (OFF) 0.3 draft](https://github.com/open-fitness-framework/off-specification/blob/main/spec/0.3/open-fitness-framework-spec.md). Builds on [`off-core`](https://github.com/open-fitness-framework/off-core).

## Vision

The OFF Evaluator (OVA) decides whether a data asset snapshot is fit for a declared purpose. It evaluates signed fitness reports against a fitness profile, under the consumer's own trust policy, at an explicit evaluation time, and returns a fitness decision (FIT, NOT_FIT or NOT_ASSESSABLE) with a trace of which evidence was accepted or excluded and why.

The deterministic evaluation procedure lives in `off-core`. The OVA is the service and tool around it: it keeps each organisation's trust policies, gathers and pins the inputs, configures and calls the evaluator, and returns everything a caller needs to repeat the evaluation. It keeps nothing else.

## Target group

- **Agents** that need a fit-for-purpose decision before using a data asset, for example to select training data or to decide whether to submit or list a dataset.
- **Data consumers and their applications**, as a service or in CI pipelines.
- **Platforms** (e.g. EUDR compliance platforms) that evaluate for their own customers, with one organisation and one set of trust policies per customer.
- **Policy owners**, who maintain their organisation's trust policies.
- **The OFF web interface** (`off-ui`, designed in `off-design`), through which people run evaluations and manage their organisation's trust policies ("Assessors you trust").

All callers come through the OFF gateway of the combined OFE + OFC + OVA deployment, which authenticates them. The OVA has no login of its own.

## Core functions (roadmap)

The first version implements the OFF core of specification 0.3-draft and no extensions. It provides:

- a **trust policy store**: versioned, immutable policies per organisation, changed only by policy administrators, with change records kept outside the policy, permanent retiring of a version (e.g. after a key leak), drafts from JWKS URLs and the OFC issuer directory, and a diff before publishing;
- **evaluation of supplied requests**, with every pinned artifact resolved from the call, the store (policies only), the OFC, mirrors or `id` locations under the retrieval controls of Section 13;
- **request building**: the OVA finds the profile and all reports about an asset in the OFC (negative and withdrawn ones included), pins their bytes and states its discovery scope in the decision;
- **open trust**: an explicit opt-out from a curated trust policy, for callers who do not (yet) decide whom to trust;
- an **HTTP API and a CLI** with the same functions, and a conformance adapter for `off-conformance`.

Each call returns the decision, the pinned request and an evaluation record. The feature list is in [`features/INDEX.md`](../features/INDEX.md).

## Success criteria

- **Documented decisions:** the OVA reproduces the core-only examples of the specification, at a pinned commit of `off-specification` `main`, six documented requests in all: Appendix A (FIT), tree-vitality orthoimagery (NOT_ASSESSABLE, NOT_FIT, FIT) and INSPIRE road network (NOT_FIT, FIT), with the examples' definition documents in `OVA_DEFINITIONS_DIR`. It reproduces each both from supplied requests and through the request builder against the OFC example environment. "Reproduces" means the same result, requirement results, traces and errors; `id`, `evaluator`, `decidedAt` and, for built requests, the discovery line of `limitations` differ by design.
- The clinical-trial submission guide (E1, E2, E4) gives an evaluation error with UNSUPPORTED_EXTENSION.
- The OVA passes the `off-conformance` class `core-evaluator` (release 0.3.0.dev1, adapter protocol v1) through its CLI. Disputed cases (e.g. `evaluator-policy-not-authorized-001`, off-specification#35) are named in the QA report.
- A request that pins a policy not in the organisation's store is an evaluation error (POLICY_UNAVAILABLE, as in off-core). A policy can never be supplied through request, report or catalogue content.
- The request builder pins negative and withdrawn reports and states its discovery scope in `limitations`.
- A decision under open trust says so in `limitations`, and the generated policy it pins is in the store, so the returned request can be re-run.
- A token without `ova:policy-admin` cannot add a policy version, and no organisation can see or pin another organisation's policy.
- Pseudonymising a `sub` changes no policy digest.
- A pull request that changes only documentation finishes CI within a minute and still satisfies the required checks. The push to `main` after merging a pull request whose last run passed, with no other code merged in between, skips the checks.
- The first release (0.1.0) publishes from its tag in one run, after a successful publish rehearsal.

## Constraints

- **Language and build:** Java 21 minimum (tested on 21 and 25), Maven Wrapper, multi-module; quality gates as in off-core and the OFC. Details in [`docs/stack.md`](stack.md).
- **Dependencies:** `org.open-fitness-framework:off-core` as a released version from Maven Central only, never a snapshot or a source build. 0.1.0 is the latest release at `/init`; the OVA needs the next release (planned as 0.2.0), which contains the fixes since 0.1.0 (the closed reason-code list of Section 11, one digest per `reportResources` id). Request building (and everything after it) needs a further release with off-core's caller-stated evidence set (off-core PROJ-19; off-core's PROJ-18 is the memory change of off-core#89).
- **License:** Apache License 2.0.
- **Architecture:**
  - `off-evaluator-core` holds the domain and knows no HTTP or picocli; `off-evaluator-server` is the HTTP adapter and the `ova` command line; the conformance adapter is a module of its own;
  - the HTTP API lives under `/v1/` and is described by a hand-written OpenAPI 3.1 document at `/openapi.json`; responses are tested against it;
  - determinism: for a given request, policy and configuration (supported definitions, built-in plug-ins), the result, requirement results, traces, errors and limitations are the same on every run and every machine. Evaluation adds no clock: `evaluatedAt` is explicit in every request, and only the request builder sets it from the clock when the caller omits it;
  - the policy store is write-once: each version is a valid `TrustPolicy`, identified by id + digest; who changed what and when is store metadata, never a member of the policy. A policy administrator can retire a version permanently: it stays listed and readable, but no request can pin it any more (PROJ-4).
- **Supported definitions:** chosen per deployment (PROJ-7). The image ships no definitions; `OVA_DEFINITIONS_DIR` names a folder of definition documents, read once at start, each supported at the exact digest of its bytes. A combined deployment puts there the definitions its OFE check plug-ins implement (today the OFE's schema conformity and attribute completeness, and the four of `off-checks-inspire-tn` where that plug-in is loaded), plus any it accepts from other assessors. Every definition is supported generic only, except the specification's example definition `https://defs.example.org/off/attribute-completeness/1.0` (Appendix A and its conformance case), which has one built-in plug-in. The specification's example definitions are configured only where the documented decisions are reproduced. No plug-in JAR loading in the first version.
- **API decisions:**
  - `GET /v1/definitions/supported` is public, like `/openapi.json`, `/livez` and `/readyz`;
  - an evaluation answers `200` with the decision, the pinned request and the evaluation record, also when the decision is an evaluation error (Section 10.1). `4xx` only for calls the OVA cannot read as a request: `400` (unreadable body or envelope), `413` (size limits), `401`/`403` (authentication), `422` (e.g. request building without a usable profile). Errors are `application/problem+json`;
  - decision `id` is a fresh `urn:uuid:` (version 4) per call; `decidedAt` comes from the clock unless the caller sets it. An `evaluatedAt` later than now (beyond 60 s clock skew) without a caller-set `decidedAt` is refused with `422`. The conformance adapter sets `decidedAt` to `evaluatedAt`;
  - a purpose that matches several profile versions in the OFC is refused with `422` (`PROFILE_AMBIGUOUS`), listing every version with id, `version` and digest; no match is `422` (`PROFILE_NOT_FOUND`). The OVA never chooses a version.
- **Trust:**
  - policies are per organisation (the `org` claim), changed only by policy administrators, and authorised independently of report content (Section 8.2). The OFC issuer directory is a source for drafts that an administrator reviews and publishes; the OVA never trusts a key because it was fetched or listed;
  - **open trust** is the one exception, and the caller chooses it explicitly per evaluation (`trust: "open"` for request building). The OVA generates a `TrustPolicy` at evaluation time from the issuers of the reports it pinned (each with its EC P-256 keys fetched at the issuer URI, `allowedDefinitions` = the definitions the profile uses; PROJ-12 narrowed this from every issuer of the OFC issuer directory, which gives the same decision at far fewer fetches), stores it in the organisation's store marked as generated, with the caller's `sub` in its change record, pins it in the request, and states in `limitations` that no curated policy was applied and every issuer of these reports with a usable key was trusted. Curated policies stay the normal case; a per-organisation default can come later.
- **Security:**
  - every signed-in call needs a JWT of the gateway: `iss`, `aud`, `exp` and `nbf` checked (60 s skew), ES256 or RS256 against the gateway's JWKS; roles `ova:evaluate` (evaluations) and `ova:policy-admin` (policy changes); the organisation from `org`;
  - all fetched content is untrusted input. Retrieval follows Section 13: HTTPS only, except `http` for hosts on the allowlist (inside the deployment, e.g. the gateway's JWKS), a host allowlist, no redirects, size and time limits; off-core's limits (16 MiB per artifact, 10,000 `reportResources`) apply on top, with a total per evaluation of `OVA_EVALUATION_MAX_TOTAL_BYTES` (by default 64 MiB, at most off-core's 256 MiB), because off-core holds verified reports at several times their size (PROJ-7);
  - no tokens, request bodies, report or policy content, key material or URL query strings in logs or error messages.
- **Data protection:** GDPR. The OVA processes no data assets, only reports, profiles and policies. The only personal data it stores is the pseudonymous `sub` of whoever changed a policy (including the caller who triggered an open-trust policy); the mapping to a person stays with the gateway. An operator command pseudonymises a `sub` on request without changing any policy bytes or digests.
- **Hosting:** none in this project. The OVA is delivered as an OCI image on GHCR and a runnable JAR. It runs in the combined OFE + OFC + OVA deployment, which owns the environments, the gateway, secrets, backups, monitoring and an EU data location. The OVA's database is its own database and role on the deployment's shared PostgreSQL instance. See [`docs/operations.md`](operations.md).
- **Retention:** decisions and requests are not stored; keeping them is the caller's responsibility, and the API documentation says so. Policy versions and their change records are kept indefinitely, so that earlier decisions stay reproducible, unless a policy administrator retired the version: a re-run under a retired version ends with POLICY_UNAVAILABLE.
- **Resources:** 1 GB memory limit per instance, idle RSS at most 256 MB; artifact bytes in flight across concurrent evaluations are bounded, so that the limit holds; several instances may run side by side.
- **UI language(s):** none of its own; API messages, OpenAPI descriptions and CLI texts are English only, no i18n. People use the OVA through `off-ui`.
- **Spec tracking:** the OVA tracks `0.3-draft`. Ambiguities are raised as issues on the specification repository.
- **Factory runtime:** the job image needs a JDK (`.factory/Dockerfile`). It has no Docker daemon, so integration tests use embedded PostgreSQL and an in-process stub OFC; the OFC example environment (`deploy/compose.examples.yml` of off-catalogue) runs only in CI.
- **Follow-ups in other repositories** (not built here):
  - `off-gateway` briefing: OVA paths under `/v1/`, `GET /v1/definitions/supported` public (anonymous, rate-limited), two OVA roles and the `org` claim;
  - `off-design`: align `system/8-trust.md` with per-organisation policies changed by administrators, plus open trust as the opt-out;
  - `off-core`: PROJ-19 "Caller-stated evidence set" (specified) and its release.
- **Schedule:** no fixed date. Product features start when PROJ-2 is done and off-core 0.2.0 is on Maven Central. v1 is done when the success criteria above pass.

## Non-goals

- Extensions E1 to E5. E4 (credential status) and E2 (retrieval of supporting evidence) come first later, then E1, E3 and E5.
- Storing decisions or requests; decision histories; decision signing.
- Scheduling, monitoring and automatic re-evaluation when new evidence, status changes or policy versions appear (Section 12).
- Ordering assessments from the OFE when evidence is missing (an agent may do this using the decision).
- Selecting a profile from natural-language purposes, or choosing among several profile versions.
- Loading definition plug-in JARs (a later feature, with a SHA-256 allowlist like the OFE's).
- Personal trust lists and lists that update automatically from the catalogue: not in v1, but possible later on the same versioned store.
- A web interface of its own; accounts, passwords or OIDC flows (they belong to the gateway).
- Publishing modules to Maven Central.
- Running a hosted OVA (staging, production) from this project.
