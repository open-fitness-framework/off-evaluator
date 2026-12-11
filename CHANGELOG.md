# Changelog

All notable changes to the OFF Evaluator (OVA) are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.1.0] - 2026-12-11

### Added

- Container image `ghcr.io/open-fitness-framework/off-evaluator` for `linux/amd64` and `linux/arm64` and the runnable JAR `ova-X.Y.Z.jar`, with the commands `ova serve`, `ova migrate`, `ova evaluate`, `ova pseudonymise` and `ova --version`.
- Health endpoints `/livez`, `/readyz` and `/health` (behind a health token) with the components `db`, `gateway-jwks` and `ofc`.
- Trust policy store in PostgreSQL: write-once policy versions per organisation with their exact bytes and digest, validation with off-core, retiring a version, a diff between versions and change records kept outside the policy.
- Sign-in through the OFF gateway (gateway-signed JWT, `org` claim, roles `ova:evaluate` and `ova:policy-admin`) and the policy administration API under `/v1/`: list, read, diff, publish and retire policy versions, and `GET /v1/caller`.
- Policy drafts from issuer keys (`POST /v1/policies/drafts`): keys from a JWKS URL, the OFC issuer directory or a base version, with every issue listed and a diff against the base.
- Resolution of the artifacts of an evaluation from supplied files, the policy store, the OFC and mirrors by digest and configured `id` locations, through one fetcher with the retrieval controls of the specification (Section 13): no redirects, size and time limits, an allowlist for `http`.
- Evaluation of supplied requests (`POST /v1/evaluations`) with decision, pinned request and evaluation record; the supported definitions of a deployment from `OVA_DEFINITIONS_DIR`, listed at `GET /v1/definitions/supported`.
- `ova evaluate`: a request evaluated from files with trust policies given as files, without a database or network.
- Request building (`POST /v1/evaluations:build`): the profile by `id` and digest or by purpose (`PROFILE_AMBIGUOUS` lists every version, the OVA never chooses one), the trust policy by `id` (its newest version) or `id` and digest, and every report the OFC lists for the asset, withdrawn ones included, up to `evaluatedAt`; the reports are pinned and evaluated, and the search is stated in the decision's `limitations` and in `record.discovery`. `ova build-and-evaluate` does the same locally with a policy file.
- Open trust (`"trust": "open"` in a build, `ova build-and-evaluate --open-trust --policy-out <file>`): a trust policy generated from the issuers of the pinned reports, with their EC P-256 keys fetched at each issuer URI, stored as a `generated` version and pinned, and stated in the decision's `limitations`.
- Policy CLI: `ova policy validate` and `ova policy diff` offline, `ova policy draft` and `ova policy publish` through a running OVA's API with a token read from a file.
- Observability: one JSON object per log line with an event catalogue and request ids (`X-Request-Id`, taken over or generated, forwarded to the OFC), `OVA_LOG_LEVEL`, and Prometheus metrics on a management port (`OVA_METRICS_ENABLED`, port `9464` by default).
- Conformance adapter `ova-conformance-adapter-X.Y.Z.jar` for off-conformance (protocol version 1, class `core-evaluator`).
- Operator command `ova pseudonymise` to erase a person's `sub` from the change records (GDPR).
- Releases with one tag and one approval: the image is tested with the end-to-end suite and scanned before it is published; JARs with SBOM, `SHA256SUMS` and attestations on the GitHub Release.
- Workflow `examples`: the documented decisions of the OFF specification (Appendix A and the INSPIRE and tree-vitality guides, supplied and built, and the clinical-trial requests) reproduced by the OVA against off-catalogue's example environment, with the pins in `.github/examples.env`; runnable locally with `.github/scripts/run-examples`.

### Changed

- A request's trust policy is matched by its digest among the caller organisation's versions, whatever `id` it pins (e.g. a location such as `…/3.json`), in the service and in `ova evaluate --policy`; a digest only another organisation holds stays `not-in-store`.
