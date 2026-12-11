# Design: PROJ-12 Open trust

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- build
|   +-- Build body reader              extended: exactly one of trustPolicy and trust ("open") (AC-1);
|   |                                  the command line reads neither, --open-trust is an option there
|   +-- OFC discovery                  extended: keeps the listed issuer of every pinned report (AC-2);
|   |                                  a pinned item without a string issuer makes an open-trust page
|   |                                  invalid (503 OFC_UNAVAILABLE), a curated build ignores it
|   +-- Open-trust policies            new: where a generated policy is kept (AC-11, AC-12, AC-20):
|   |                                  the policy store (stored / reused / retired) or, on the command
|   |                                  line, no store (generated)
|   +-- Request builder                extended: for trust "open" no policy lookup; after discovery the
|   |                                  issuers go to the generator, the policy is kept, pinned and the
|   |                                  open-trust sentence follows the discovery line (AC-14);
|   |                                  OPEN_TRUST_NO_ISSUER / OPEN_TRUST_RETIRED refusals (AC-8, AC-12)
|   +-- Build outcome                  extended: the decision carries the open-trust record (AC-16)
+-- policy
|   +-- Open-trust generator           new: issuers → keys (PROJ-8's JWKS reading and fetches, but
|   |                                  per-issuer leave-out instead of all-or-nothing, AC-3 to AC-7),
|   |                                  duplicate kids across and within issuers (AC-6), the policy
|   |                                  urn:ova:open-trust as JCS bytes with version = SHA-256 of the
|   |                                  JCS without version (AC-9, AC-10), checked by off-core
|   +-- Draft fetches                  extended: the log event name is a parameter, so open-trust
|                                      fetches log open-trust.fetch instead of draft.fetch
+-- evaluate
    +-- Policy authority               extended: the pinned policy's state together with its kind
    +-- Evaluation record              extended: record.trustPolicy.kind (AC-15)

off-evaluator-server
+-- http/Build API                     trust "open" passes the caller's sub; problems
|                                      OPEN_TRUST_NO_ISSUER (issuers) and OPEN_TRUST_RETIRED (digest);
|                                      policy.change with action generated when a version is stored;
|                                      trust label on the evaluation metrics (AC-21, AC-22)
+-- http/Evaluation JSON               record.openTrust, record.trustPolicy.kind
+-- cli/Build-and-evaluate command     --open-trust and --policy-out (AC-19, AC-20)
+-- metrics                            trust label; ova_open_trust_policies_total{result},
|                                      ova_open_trust_issuers_total{outcome}
+-- resources                          openapi.yaml, problem catalogue, event catalogue
                                       (open-trust.generated, open-trust.fetch, policy.change action)

off-evaluator-e2e
+-- issuer JWKS over https             test CA and certificate made with keytool at test time,
|                                      ten issuers on one TLS stub of the E2E run
+-- Open-trust E2E tests               the CLI round trip with OVA_FETCH_CA_FILE (AC-26) and
                                       1,000 reports from 10 issuers within 20 s (AC-27)
```

## B) Data Model
- **Stored:** a generated policy is an ordinary policy version of the caller's organisation in the existing tables (PROJ-4): kind `generated`, id `urn:ova:open-trust`, `version` = the SHA-256 of its content, exact JCS bytes, with one change record (action `generated`, the caller's `sub`). One version per distinct content and organisation; nothing new in the schema.
- **In memory, per build only:** the listed issuer of each pinned report; the fetched JWKS bytes (at most 256 KiB each, dropped when key fetching ends); per issuer its outcome (trusted with the number of keys, or left out with code and cause) and the key notes.
- **The generated policy:** `specVersion` `0.3-draft`, `type` `TrustPolicy`, `id` `urn:ova:open-trust`, `version`, `trustedIssuers` sorted by issuer URI, each with `issuer`, `keys` (id, algorithm `ES256`, key reduced to `kty`, `crv`, `x`, `y`, as PROJ-8 does) and `allowedDefinitions` (the profile's distinct definitions, sorted by id, then digest value). Nothing else.
- **record.openTrust:** `policy` (`stored`, `reused`; `generated` on the command line), `issuers` (sorted by URI: `issuer`, `trusted`, `keys` or `code` and `cause`), `notes` (`issuer`, `code`, `kid` or `position`).

## C) Technical Decisions
- **The generator reuses PROJ-8's key rules, not its outcome** (AC-3 to AC-6): the same JWKS reading (private members refuse the JWKS, the first broken rule leaves a key out with its note) and the same fetch table (one fetch per URL, 8 at a time, 256 KiB and 5 s each through the one fetcher, nothing cached). Where a draft fails as a whole, open trust leaves the issuer out with one code (`JWKS_UNAVAILABLE` with `cause`, `JWKS_TOO_LARGE`, `JWKS_INVALID`, `JWKS_PRIVATE_KEY`, `NO_USABLE_KEY`) and goes on.
- **Issuers:** the distinct `issuer` strings the OFC listed for the pinned reports, compared exactly. An issuer that is not an absolute `https` URI (off-core's rule) is `ISSUER_NOT_HTTPS` and nothing is fetched; the JWKS of every other issuer is fetched at the issuer URI without its fragment, so issuers differing only in their fragment share one fetch (EC-3). An `https` URI the fetch rules refuse (e.g. user information) is `JWKS_UNAVAILABLE` with cause `refused`.
- **Duplicate key ids** (AC-6): counted over the usable keys of all issuers, including twice within one JWKS; such a key is left out for every issuer concerned with one `DUPLICATE_KID` note per issuer and kid; an issuer left without keys becomes `NO_USABLE_KEY`.
- **One deadline for key fetching** (AC-7): the earlier of 30 s after key fetching began and the build's `OVA_RESOLVE_DEADLINE`; open fetches then count as `JWKS_UNAVAILABLE` with cause `timeout`. If the build deadline has already passed, the reports are still evaluated and get PROJ-11's `RESOURCE_LIMIT` decision, as for a curated build.
- **Content version** (AC-10): the policy is assembled without `version`, written as JCS, hashed with SHA-256 (lower-case hex), `version` is added and the whole policy is written as JCS again; those are the stored and pinned bytes. Sorting issuers by URI and keys in JWKS order makes the same inputs give the same bytes (AC-18).
- **Keeping a generated policy** (AC-11, AC-12): the store's existing `add` with kind `generated` already gives "added" (stored, with change record), "identical bytes held" (reused) and "identical bytes retired" (`422 OPEN_TRUST_RETIRED` with `digest`), and its unique constraints make concurrent builds leave one version and one change record. A store outage throws as everywhere else and becomes `503 STORE_UNAVAILABLE` with `Retry-After`.
- **The request before discovery** (PROJ-11 AC-12) is checked with a placeholder policy reference (`urn:ova:open-trust` and the SHA-256 of no bytes), since the generated policy has no `requiredExtensions`; the final request pins the generated policy.
- **Statement** (AC-14): PROJ-11's discovery line (also its stopped variant) + " Open trust: no curated trust policy was applied; every issuer of these reports with a usable EC P-256 key was trusted for the profile's definitions." in the one evidence-set statement; also at the start of the OVA's own `RESOURCE_LIMIT` decision, as for the discovery line.
- **`record.trustPolicy.kind`** (AC-15): the policy authority answers the state and the kind of the pinned version in one store query; `not-in-store` and the command line's files have no kind.
- **The command line** (AC-19, AC-20): `--open-trust` replaces `--policy` (exactly one), `--policy-out` only with it; its folder is checked for writing (the file is created if missing, an existing one is opened for writing without changing it) before anything is fetched. The generated policy is written to the file before the evaluation, then it is the only authorized policy and the only policy source. `record.openTrust.policy` is `generated`. `OPEN_TRUST_NO_ISSUER` exits `1` with each issuer and its code on stderr; `OPEN_TRUST_RETIRED` cannot happen there.
- **Events** (AC-21): `open-trust.generated` with `issuers`, `trusted`, `leftOut`, `keys`, `policy` (`stored`, `reused`, `refused`; `generated` on the command line) and `durationMs`; `open-trust.fetch` per JWKS fetch with scheme, host and path only (as `draft.fetch`); when a version is stored, `policy.change` with action `generated`, result `changed`, the digest and the caller's `sub`. No issuer URI, key or kid in any event.
- **Metrics** (AC-22): `trust` (`curated`, `open`) on `ova_evaluations_total` and `ova_evaluation_duration_seconds`; supplied evaluations are `curated`. `ova_open_trust_policies_total{result}` and `ova_open_trust_issuers_total{outcome}` count per open-trust build. Stored versions also count in `ova_policy_changes_total` with action `generated`.

## D) Dependencies
- No new packages. Test keys, the test CA and the TLS certificates are made at test time with the JDK (`KeyPairGenerator`, `keytool`), as in PROJ-8's tests.

## E) Backend Needed?
Yes: it extends the build API and the CLI, fetches issuer keys and writes generated versions to the policy store.

## F) Operations
- **New dependencies → health check:** none; issuer JWKS URLs differ per build and are not configuration (as for drafts).
- **New state → `state`:** none; generated versions are rows in the existing policy tables. `docs/operations.md` says that they build up per organisation and how retiring works (AC-24).
- **New secrets (names only):** none.
- **Feature flag:** none; open trust is chosen per call by the caller.
- **Changed limits:** none. `docs/operations.md` gets the issuer JWKS of open trust in the list of contacted locations, generated versions, the new metrics and the CLI options.

## G) Cost drivers
- **AC-19, AC-20 (CLI with `--policy-out`):** a second keeping of the policy (file instead of store), a writable-path check before fetching, a policy source filled during the build · listed in the spec.
- **AC-26 (CLI round trip in E2E over TLS):** a TLS stub with a CA made by `keytool` in the E2E run, ten signed issuers · listed in the spec.
- **AC-27 (1,000 reports from 10 issuers within 20 s):** ten JWKS fetches at most 8 at a time before 1,000 report fetches; well inside the limit · listed in the spec.
- **AC-25 (integration tests over TLS on the service path):** the server tests start a TLS stub with keys and CA made at test time · **not listed**, cheaper variant: test the service path over `http` with an allowlisted host and only the CLI over TLS.

## H) Consequences
At the load from the spec (a handful of issuers per asset, 1,000 reports from 10 issuers in E2E):
- **Memory:** at most 8 JWKS of at most 256 KiB in flight per build (2 MiB worst case), outside the byte budget like PROJ-8's draft fetches; the rest unchanged. Container limit 1 GB unchanged.
- **Response time:** one JWKS round trip per distinct issuer (in parallel, 8 at a time) plus one insert or lookup in the store; normally well under a second on top of PROJ-11's build.
- **Storage growth:** one generated version (a few KiB per issuer) per distinct content and organisation; repeated builds with unchanged keys add nothing.
- **Running cost:** none.

## Decision Log
- **Decision:** the generator lives in `policy` next to the drafts and reuses their JWKS reading and fetch table | **Simpler alternative:** call PolicyDrafts with a synthetic draft body | **Why not enough:** a draft fails as a whole on any issue, while AC-5 and AC-6 leave single issuers and keys out and go on. (2026-12-11)
- **Decision:** keeping the generated policy is a small interface with a store and a command-line implementation | **Simpler alternative:** the builder writes to the store directly | **Why not enough:** the command line has no store and writes a file instead (AC-20). (2026-12-11)
- **Decision:** a `version` conflict (an administrator published other bytes as `urn:ova:open-trust` with the same version) uses that stored version: reused when it is not retired, `OPEN_TRUST_RETIRED` when it is | **Simpler alternative:** answer 500 | **Why not enough:** the content is the same by construction of the version; refusing the build would let a publish block open trust for no reason. (2026-12-11)
- **Decision:** the open-trust record says `generated` on the command line | **Simpler alternative:** `stored` | **Why not enough:** nothing is stored there (AC-20). (2026-12-11)
- **Decision:** key fetches of open trust are counted in no fetch metric | **Simpler alternative:** count them in `ova_draft_fetches_total` | **Why not enough:** that metric counts drafts of administrators; AC-22 asks only for policies and issuers, which `ova_open_trust_issuers_total` covers. (2026-12-11)

## Implementation
- **Core:** `policy/OpenTrust` generates the policy (per-issuer leave-out, key notes, `DUPLICATE_KID`, JCS bytes and `version`) through the draft fetch table, which now logs its fetches as `open-trust.fetch` for open trust. `build/OpenTrustPolicies` keeps the generated policy (store: `stored`, `reused` or `OPEN_TRUST_RETIRED`; CLI: the `--policy-out` file). `RequestBuilder` takes `trust: "open"`, asks the OFC listing for issuers and adds the open-trust sentence to the discovery line. `record.trustPolicy.kind` comes from the policy store.
- **Server:** the build API answers `OPEN_TRUST_NO_ISSUER` (with `issuers`) and `OPEN_TRUST_RETIRED` (with `digest`), adds `record.openTrust`, logs `policy.change` with action `generated` when a version is stored, and labels the evaluation metrics with `trust`. `ova build-and-evaluate` has `--open-trust` and `--policy-out`.
- **Deviations from the design:** none in behaviour. The command line reads policies from files, so its `record.trustPolicy` has no `kind` (AC-15 names versions of the organisation's store); the PROJ-7 test that compares CLI and API records now leaves `kind` out of the comparison. The `open-trust.generated` event has a field named `policy` (AC-21), so the event catalogue test allows that one name for that event (it holds `stored`, `reused` or `refused`, never policy content).
- **Tests:** the JDK's HTTPS test server stalls on parallel TLS handshakes when its handlers run on virtual threads; the TLS stubs of the tests use platform threads. The server tests share one TLS stub helper (`JsonStubs`), formerly part of `DraftApiTest`.
