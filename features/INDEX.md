# Features

> Central overview. `/init` created the feature map, `/write-spec` writes the specs, the factory maintains the status.

Next free ID: PROJ-18

| ID | Feature | Type | Status | Folder |
|----|---------|------|--------|--------|
| PROJ-1 | Conventions check | Platform | Done | [PROJ-1-conventions-check](PROJ-1-conventions-check/) |
| PROJ-2 | CI and test environment (Java 21/25 through factory-pipelines v0.4.0, image, PostgreSQL in compose, minimal `serve` and `migrate`) | Platform | Done | [PROJ-2-ci-test](PROJ-2-ci-test/) |
| PROJ-3 | Health check (`db`, `gateway-jwks`, `ofc`) | Platform | Done | [PROJ-3-health-check](PROJ-3-health-check/) |
| PROJ-4 | Trust policy store: PostgreSQL schema, write-once versions per organisation, change records outside the policy, validation with off-core, permanent retiring of a version, diff between versions, operator command to pseudonymise a `sub` | Product | Done | [PROJ-4-policy-store](PROJ-4-policy-store/) |
| PROJ-5 | Gateway authentication and policy administration API: gateway JWT and JWKS, `org` and the roles `ova:evaluate` and `ova:policy-admin`, `GET /v1/caller`, list, read, diff, publish and retire policy versions under `/v1/`, the one Section 13 fetcher (first used for the gateway JWKS) | Product | Done | [PROJ-5-gateway-policy-api](PROJ-5-gateway-policy-api/) |
| PROJ-6 | Resolvers and retrieval controls: supplied files, policy store (policies only), OFC and mirrors by digest (`artifacts/sha256/…`), `id` locations under configured prefixes, no redirects, through the Section 13 fetcher of PROJ-5, `410` noted, resolution record, limits and deadline, bounded cache by digest | Product | Done | [PROJ-6-resolvers](PROJ-6-resolvers/) |
| PROJ-7 | Evaluation of supplied requests: supported definitions per deployment from `OVA_DEFINITIONS_DIR` (built-in §7.3 plug-in, all others generic only), public `GET /v1/definitions/supported`, `POST /v1/evaluations` (raw request or multipart with files) with decision, pinned request and evaluation record, decision `id`, `decidedAt` and `evaluator.id`, body limit and in-flight byte budget | Product | Done | [PROJ-7-evaluation](PROJ-7-evaluation/) |
| PROJ-8 | Policy drafts from issuer keys: stateless `POST /v1/policies/drafts` for policy administrators, keys per issuer from a JWKS URL, the OFC issuer directory (issuer URI, never `jwksUrl`) or a base version, EC P-256 keys only with notes for the rest, `allowedDefinitions` chosen by an administrator, failure with every issue listed, diff against the base | Product | Done | [PROJ-8-policy-drafts](PROJ-8-policy-drafts/) |
| PROJ-9 | CLI evaluation and conformance adapter: `ova evaluate` from files without a database or network (policies as files, `--json`, opt-in `--fail-unless-fit`), a runnable adapter JAR for off-conformance protocol v1 class `core-evaluator`, and a CI workflow running off-conformance 0.3.0.dev1 | Product | Done | [PROJ-9-cli-evaluation-conformance](PROJ-9-cli-evaluation-conformance/) |
| PROJ-10 | Release through the factory-pipelines v0.4.2 release component: image (amd64, arm64) tested with the E2E suite, `ova-X.Y.Z.jar` and `ova-conformance-adapter-X.Y.Z.jar` with SBOM and `SHA256SUMS`, `CHANGELOG.md` and `scripts/release/prepare`, approval on `release`; rehearsal on `v0.1.0-rc.1` and the first release as human steps after the merge | Platform | Done | [PROJ-10-release](PROJ-10-release/) |
| PROJ-11 | Request building through OFC discovery: `POST /v1/evaluations:build` with profile by id + digest or purpose (`PROFILE_AMBIGUOUS`, `PROFILE_NOT_FOUND`) and policy by id (newest) or id + digest, all reports by asset with `withdrawn=include` up to `evaluatedAt`, pinned by the OFC byte URL and sorted by digest, the discovery line in `limitations` through off-core PROJ-19 (caller-stated evidence set), `record.discovery`, a local `ova build-and-evaluate` | Product | Done | [PROJ-11-request-building](PROJ-11-request-building/) |
| PROJ-12 | Open trust: `trust: "open"` in request building, a policy `urn:ova:open-trust` generated from the issuers of the pinned reports (keys from each issuer URI, unusable issuers left out), its version from its content, stored as generated or reused and pinned, stated in the evidence-set statement, `record.openTrust`, `ova build-and-evaluate --open-trust --policy-out` | Product | Done | [PROJ-12-open-trust](PROJ-12-open-trust/) |
| PROJ-13 | Application observability: JSON log lines with `X-Request-Id` (taken over or generated, forwarded to the OFC only) and an event catalogue in resources that a test enforces, `sub` only on policy changes, stack frames without messages, Prometheus metrics on a management port (off by default), idle RSS at most 256 MiB tested | Product | Done | [PROJ-13-observability](PROJ-13-observability/) |
| PROJ-14 | Specification examples end to end: a non-required CI workflow `examples` against off-catalogue v0.1.1's example environment (examples of off-specification `6caf96d`, two pinned checkouts, nothing copied): the six documented requests through `POST /v1/evaluations` and `POST /v1/evaluations:build`, compared with the expected decisions, the clinical-trial requests as `UNSUPPORTED_EXTENSION`; a pinned trust policy matched by digest within the organisation (amends PROJ-7, PROJ-9) | Product | Done | [PROJ-14-specification-examples](PROJ-14-specification-examples/) |
| PROJ-15 | Policy CLI: `ova policy validate` and `diff` offline, `draft` and `publish` through a running OVA's API (`--api`, `--token-file`), split off from PROJ-9 | Product | Done | [PROJ-15-policy-cli](PROJ-15-policy-cli/) |
| PROJ-16 | Verify complete discovery and replay | Product | Planned | [PROJ-16-discovery-replay-regression](PROJ-16-discovery-replay-regression/) |
| PROJ-17 | Evaluate once and reuse the report inventory | Product | Planned | [PROJ-17-single-pass-evaluation](PROJ-17-single-pass-evaluation/) |

**Build order:**
```
P0: PROJ-1 → PROJ-2 → PROJ-4 → PROJ-5 → PROJ-6 → PROJ-7
P1: PROJ-3 (after PROJ-6) ∥ PROJ-8 (after PROJ-5 to PROJ-7) → PROJ-9 (after PROJ-7) → PROJ-10 (after PROJ-3, PROJ-9)
P2: PROJ-15 (after PROJ-8, PROJ-9) ∥ PROJ-11 (after PROJ-7, PROJ-9, PROJ-13 and the off-core release with off-core PROJ-19) → PROJ-12 (after PROJ-8, PROJ-11, PROJ-13) ∥ PROJ-13 (after PROJ-7 to PROJ-9, PROJ-15) → PROJ-14 (after PROJ-9, PROJ-11)
Follow-up: PROJ-16 (after PROJ-11) → PROJ-17 (after PROJ-7 and PROJ-16)
Product features start as soon as PROJ-2 is done and off-core 0.2.0 is on Maven Central.
```

Dependencies in detail (each spec's own Dependencies section decides; check it before every handover): PROJ-2 ← 1 · PROJ-3 ← 2, 4, 5, 6 · PROJ-4 ← 2, off-core 0.2.0 · PROJ-5 ← 4 · PROJ-6 ← 2, 4, 5 · PROJ-7 ← 2, 4, 5, 6 · PROJ-8 ← 2, 4, 5, 6, 7 · PROJ-9 ← 2, 6, 7 · PROJ-10 ← 2, 3, 9 · PROJ-11 ← 2, 4, 5, 6, 7, 9, 13, 15, off-core PROJ-19 released · PROJ-12 ← 2, 4, 5, 6, 7, 8, 11, 13 · PROJ-13 ← 2, 3, 4, 5, 6, 7, 8, 9, 15 · PROJ-14 ← 2, 4, 5, 6, 7, 9, 11 · PROJ-15 ← 2, 4, 5, 7, 8, 9 · PROJ-16 ← 7, 11 · PROJ-17 ← 7, 16

PROJ-10 (release) is specified as soon as PROJ-9 is, so that the release path is tested long before the first real tag.

**Status:** `Roadmap` (no spec yet) → `Planned` (spec written) → `Done` (merged; the factory sets it on the default branch). The progress in between is shown on the board.
