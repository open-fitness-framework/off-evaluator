# Design: PROJ-4 Trust Policy Store

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- policy                      the store as the rest of the OVA sees it
|   +-- Policy store            add, list, read, newest version, authorized set, retire, diff, pseudonymise
|   +-- Input rules             organisation and sub: 1 to 255 characters, no "erased:" sub; 16 MiB limit
|   +-- Policy diff             compares two valid policies by meaning, with the specification's defaults
|   +-- Results                 one result type per operation: added, already stored, version conflict,
|                               invalid policy (pointer + code), too large, retired, not found, ...
+-- db
|   +-- Policy repository       the SQL behind the store (JDBI), one transaction per change
|   +-- Data source             connection from the same settings `ova migrate` reads
+-- resources/db/migration
    +-- V1 policy store         the first migration: versions and change records

off-evaluator-server
+-- cli
    +-- ova pseudonymise        operator command next to `ova migrate`
```

The HTTP API (PROJ-5) and the `ova policy` commands (PROJ-9) will call the policy store; in this feature only `ova pseudonymise` and the tests do.

## B) Data Model

**Policy version** (one row per stored version):
- organisation (1 to 255 characters), policy `id`, `version` (compared exactly, never ordered)
- digest: SHA-256 of the exact bytes, as off-core computes it (a byte digest, not JCS)
- the exact bytes and their size
- kind: `published` or `generated`
- retired: yes or no
- a running number that gives the publication order

Rules held by the database, so that every instance sharing it obeys them: organisation + policy `id` + digest is unique, and organisation + policy `id` + `version` is unique. Bytes are never changed; retiring only flips "retired".

**Change record** (its own table, never inside a policy):
- the version it belongs to
- action: `published`, `generated` or `retired`
- the `sub` of whoever acted, and the time from the OVA's clock

"Added by" and "retired by/at" in the list come from these records, so the `sub` lives in exactly one place, and pseudonymising touches only that table.

Stored in: PostgreSQL, the `ova` database, created by `ova migrate` (first Flyway migration). Limit per version: 16 MiB, checked before the bytes are read as JSON.

## C) Technical Decisions
- **Validation is off-core's alone:** the bytes go through off-core 0.2.0's `TrustPolicy` reader; all violations come back at once as pointer + code. off-core's messages are not passed on, because they can quote policy content (e.g. a wrong `kty`).
- **Adding is one transaction:** the version and its first change record are written together. "Insert unless a unique rule is hit" lets the database settle races: of two different uploads with the same `version` exactly one wins; two identical uploads give one version and one record. After a hit, the store looks at what is stored and answers "already stored", "version conflict (stored digest …)" or "retired".
- **Retiring is one transaction:** "mark as retired if not yet retired" plus the `retired` record, both or neither. A second retirement finds nothing to mark and says "already retired".
- **Organisations never see each other:** every query filters by organisation; another organisation's version gives the same "not found" as a version that does not exist.
- **Newest version** is the newest not retired version in publication order, never by comparing `version` values.
- **Authorized set** is a set of off-core `ArtifactRef` (policy `id` + digest), the type off-core's evaluator takes (PROJ-7).
- **Diff by meaning:** both sides are read with off-core, then compared: `id` and `version`; issuers matched by `issuer`; keys matched by key `id`; `allowedDefinitions` and `allowedMethods` matched by `id` + digest, where a removed and an added definition with the same `id` become one "digest changed" entry; `maxAssessmentAgeSeconds`, `allowedCoverage` and `evidenceAccess` old → new. Defaults are applied first (`allowedCoverage` = `["complete"]`, `evidenceAccess` = `summary`), so leaving out a default is no change; a value that comes from a default is marked as such. An omitted `allowedMethods` or `maxAssessmentAgeSeconds` is shown as "not set" (no restriction). The result also says whether the two policies have the same `id` and whether the digests are equal. It holds no retired state, no change records and no judging labels.
- **Errors:** an unreachable database or a failing statement becomes one "store unavailable" error without content; nothing is left half-written because each change is one transaction.
- **Pseudonymising** is one SQL statement inside one transaction: every change record of the `sub`, in every organisation, gets the same new `erased:<uuid>`; it returns how many records and organisations it touched. The random UUID and the clock are injected for tests.
- **`ova pseudonymise --sub S [--json]`:** checks the `sub` before it reads settings or connects (exit `2`), reads only the `ova migrate` settings, prints the pseudonym and the counts (or "nothing to do"), writes one log line to stderr without S, exit `1` on any database failure.

## D) Dependencies
- `org.open-fitness-framework:off-core` raised from 0.1.0 to 0.2.0 (validation and digests)
- `org.jdbi:jdbi3-core` in `off-evaluator-core` (already planned in `docs/stack.md`): SQL with named parameters and transactions
- `off-evaluator-server` uses Jackson (already present) for the `--json` output

## E) Backend Needed?
Yes, because policies must be kept in a shared database that several OVA instances use at the same time.

## F) Operations
- **New dependencies → health check:** none new; the database is already the `db` component (PROJ-3).
- **New state → `state`:** none new; two tables in the existing `ova` database (already listed in `docs/operations.md`, section 3). `state` in `.factory/delivery.json` stays empty (operating mode "delivered").
- **New secrets (names only):** none.
- **Feature flag:** none (no caller exists before PROJ-5).
- **Runbook:** "Erasure of a `sub`" in `docs/operations.md`, section 10.

## Decision Log
- **Decision:** `sub` only in change records; "added by" and "retired by" are read from them | **Alternative:** extra columns on the version row | **Trade-off:** one join when listing, but pseudonymising has to touch one table only and can't miss a copy (2026-12-09)
- **Decision:** violations exposed as pointer + code without off-core's message | **Alternative:** pass the message through | **Trade-off:** less explanation for the caller, but no policy content in refusals, as the spec requires (2026-12-09)
- **Decision:** JDBI core only, without the SQL object API | **Alternative:** SQL object interfaces | **Trade-off:** a little more code in the repository, one dependency less (2026-12-09)
- **Decision:** omitted `allowedMethods` / `maxAssessmentAgeSeconds` shown as "not set" | **Alternative:** hide the entry | **Trade-off:** adding a first restriction stays visible as a change, without judging it (2026-12-09)
