# QA Report: PROJ-12 Open trust (#57)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-11 · **Commit:** `d17dd34` (branch `factory/57`, rebased onto `main`)

## Result
**Production-ready:** Yes
- Acceptance criteria: 27 of 27 passed (AC-26 and AC-27 run from the runnable JAR in the factory container, which has no Docker daemon; CI runs the same tests from the image)
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `trust: "open"` in place of `trustPolicy`; both → `CONFLICTING_MEMBER /trust`, neither → `MISSING_MEMBER /trustPolicy`, another value → `INVALID_VALUE /trust`, all `422 BUILD_INVALID` (`BuildBodyReaderTest`, `OpenTrustApiTest`).
- ✅ AC-2: the issuers are the distinct `issuer` values of the pinned listings; a listing without `issuer` makes the search fail (`OpenTrustBuildIntegrationTest`).
- ✅ AC-3: JWKS fetched at the issuer URI without fragment through the one fetcher with the draft limits; one fetch per URL; at most 8 in parallel; `ISSUER_NOT_HTTPS` without a fetch (`OpenTrustTest`).
- ✅ AC-4: usable keys and the notes `KEY_NOT_P256`, `KEY_WITHOUT_KID`, `KEY_KID_NOT_HTTPS`, `KEY_ALG_NOT_ES256`, `KEY_USE_NOT_SIG` as in drafts (`OpenTrustTest.keysLeftOutGetNotesAsInDrafts`).
- ✅ AC-5: `JWKS_UNAVAILABLE` (with `cause`), `JWKS_TOO_LARGE`, `JWKS_INVALID`, `JWKS_PRIVATE_KEY`, `NO_USABLE_KEY` leave single issuers out and the build goes on (`OpenTrustTest`).
- ✅ AC-6: `DUPLICATE_KID` across issuers and within one JWKS; an issuer without keys left → `NO_USABLE_KEY` (`OpenTrustTest`).
- ✅ AC-7: key fetching ends at the earlier of 30 s and the build deadline; open fetches count as `JWKS_UNAVAILABLE` / `timeout` (`OpenTrustTest.keyFetchingEndsAtItsDeadline`).
- ✅ AC-8: no issuer left (also with no report) → `422 OPEN_TRUST_NO_ISSUER` with every issuer and its code; nothing stored (`OpenTrustBuildIntegrationTest`, `OpenTrustApiTest`).
- ✅ AC-9: the generated policy has exactly the members of the AC, issuers in byte order, sorted distinct definitions; off-core reads it (`OpenTrustTest`).
- ✅ AC-10: `version` = SHA-256 of the JCS form without it, checked against a policy written by hand; same input in any order → same bytes (`OpenTrustTest`).
- ✅ AC-11: stored as `generated` with change record `generated` and the caller's `sub`; identical bytes reused without a new record; concurrent builds leave one version and one record (`OpenTrustBuildIntegrationTest`, `OpenTrustApiTest`).
- ✅ AC-12: retired identical bytes → `422 OPEN_TRUST_RETIRED` with the digest; store not reachable → `503 STORE_UNAVAILABLE` (`OpenTrustBuildIntegrationTest`, `OpenTrustApiTest`).
- ✅ AC-13: the request pins `urn:ova:open-trust` with its digest; the version is listed with kind `generated`, readable and retirable through the API (`OpenTrustApiTest`).
- ✅ AC-14: the statement is the discovery line plus the open-trust sentence, one line (core, server, CLI and E2E tests).
- ✅ AC-15: `record.trustPolicy.kind` is `published` or `generated` for versions of the organisation; none for `not-in-store` (and none on the command line, which reads files) (`EvaluationApiTest`, `OpenTrustApiTest`).
- ✅ AC-16: `record.openTrust` with `policy`, sorted `issuers` (`trusted`, `keys` or `code`/`cause`) and `notes` (`OpenTrustBuildIntegrationTest`, `OpenTrustApiTest`).
- ✅ AC-17: the returned request posted to `POST /v1/evaluations` gives the same decision except `id`, `decidedAt` and the first limitation (`OpenTrustBuildIntegrationTest`, `OpenTrustApiTest`).
- ✅ AC-18: two builds with the same input give byte-identical policies and requests (`OpenTrustBuildIntegrationTest.theSameBuildReusesTheVersionAndGivesTheSameBytes`).
- ✅ AC-19: exactly one of `--policy` and `--open-trust`, `--policy-out` only with `--open-trust`, an unwritable path → exit 2 before anything is fetched (`BuildAndEvaluateCommandTest`).
- ✅ AC-20: the file holds the exact pinned bytes (an existing file is replaced), nothing stored, `record.openTrust.policy` = `generated`; `OPEN_TRUST_NO_ISSUER` exits 1 with every issuer and code on stderr; `ova evaluate --request … --policy <file>` gives the same decision (`BuildAndEvaluateCommandTest`).
- ✅ AC-21: `open-trust.generated` with `issuers`, `trusted`, `leftOut`, `keys`, `policy`, `durationMs` and no issuer URI, key or kid; `policy.change` with action `generated` and the `sub`; events and problem codes in their catalogues (`OpenTrustApiTest`, `EventCatalogueTest`, `ProblemCatalogueTest`).
- ✅ AC-22: `trust` label (`curated`, `open`) on the evaluation metrics, `ova_open_trust_policies_total{result}`, `ova_open_trust_issuers_total{outcome}` (`OpenTrustApiTest`, `ServeObservabilityTest`).
- ✅ AC-23: `openapi.yaml` describes `trust`, `record.openTrust`, `kind` and both problems; every answer in the server tests is validated against it.
- ✅ AC-24: `docs/operations.md` names generated versions (one per distinct content, `urn:ova:open-trust`), retiring, kind `generated` and the CLI options `--open-trust` and `--policy-out` (checked by reading; no test reads `docs/`).
- ✅ AC-25: the integration tests cover every code of AC-3/AC-5, `DUPLICATE_KID` both ways, `OPEN_TRUST_NO_ISSUER`, reuse, `OPEN_TRUST_RETIRED`, the AC-10 version, concurrency; `OpenTrustApiTest` covers the service path with issuer JWKS over TLS: FIT with the AC-14 statement, version listed as `generated`, reuse and the AC-17 re-run.
- ✅ AC-26: `OpenTrustE2eTest` serves the issuer JWKS over `https` on `localhost` with a CA and certificate made by keytool at test time, passes the CA through `OVA_FETCH_CA_FILE`, gets FIT with the statement and re-runs the saved request and policy with `ova evaluate`. Run here from the runnable JAR (`E2E_OVA_JAR`); CI runs it from the image.
- ✅ AC-27: 1,000 reports of about 2 KiB from 10 issuers, exit after 5.1 s (limit 20 s); see below.

## Edge Cases
- ✅ EC-1: an RSA-only JWKS → `NO_USABLE_KEY` with note `KEY_NOT_P256`; its report is excluded with `UNTRUSTED_ISSUER`.
- ✅ EC-2: no report → `OPEN_TRUST_NO_ISSUER` with empty `issuers`.
- ✅ EC-3: two issuer URIs differing only in the fragment → one fetch, both left out (`DUPLICATE_KID`, `NO_USABLE_KEY`).
- ✅ EC-4: after retiring, a new key gives new content, a new version is stored and the build goes on.
- ✅ EC-5: the listed issuer is trusted, the report whose credential names another issuer is excluded with `UNTRUSTED_ISSUER`.
- ✅ EC-6: 10,500 listings → discovery stops, `RESOURCE_LIMIT`, the stopped statement followed by the open-trust sentence.
- ✅ EC-7: a curated build naming `urn:ova:open-trust` pins the newest generated version and generates nothing.
- ✅ EC-8: a redirect → `JWKS_UNAVAILABLE` with `cause` `status`.
- ✅ EC-9: one issuer in 10,500 listings is fetched once.

## Measured Limits
- ✅ AC-27: 5.13 s and 5.06 s (two runs) for 1,000 reports of about 2 KiB from 10 issuers (limit 20 s) · Method: `OpenTrustE2eTest.ac27…` makes 10 issuers with keys at test time, serves their JWKS over `https` from the test, lists 100 signed reports of 2,048 bytes per issuer at the stub OFC and measures from the start of `ova build-and-evaluate --open-trust` to its exit; run here from the runnable JAR (JVM start included) because the factory container has no Docker daemon; CI measures the same from the image.
- ✅ AC-7: key fetching stopped at the build deadline (500 ms in the test) with every open fetch as `timeout` (`OpenTrustTest`).

## Bugs
- None open. Found and fixed during QA: the JDK's HTTPS test server stalled on parallel TLS handshakes when its handlers ran on virtual threads (test stub only); the TLS stubs now use platform threads.

## Security
- No findings. Issuer URIs come from the OFC (untrusted) and are fetched only through the one fetcher with the allowlist, private-address protection, size and time limits and no redirects. Generated versions go only into the caller's organisation; a retired version is never sidestepped. Logs carry counts only (`open-trust.generated`); the per-fetch event logs scheme, host and path like `draft.fetch`. No key, certificate or token is committed: all are made at test time.

## Automated Tests
- Unit/integration: `OpenTrustTest` (11), `OpenTrustBuildIntegrationTest` (11), `BuildBodyReaderTest`, `OpenTrustApiTest` (4, TLS), `BuildAndEvaluateCommandTest` (+4), catalogue and metrics tests; `./mvnw -B verify` green with coverage.
- E2E: `OpenTrustE2eTest` (AC-26, AC-27), green from the runnable JAR.

## Screenshots
- None: no user interface (API and CLI only).
