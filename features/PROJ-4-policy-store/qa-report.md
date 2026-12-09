# QA Report: PROJ-4 Trust Policy Store (#9)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-09 · **Commit:** `ee86aaa` (code under test; this report is committed on top)

## Result
**Production-ready:** Yes
- Acceptance criteria: 34 of 34 passed
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

How it was tested: the store through its core API against embedded PostgreSQL 19, migrated by the same migrator as `ova migrate` (`PolicyStoreIntegrationTest`, `PolicyDifferTest`, `StoreInputTest`, `DatabaseMigratorIntegrationTest`); the command through picocli (`PseudonymiseCommandTest`); and by hand with the runnable JAR against a local embedded PostgreSQL: `migrate` twice (1, then 0 migrations), adding the Appendix A.3 example for two organisations, retiring, re-adding the retired bytes (refused), `pseudonymise` (3 records, 2 organisations) and a second run with `--json` (nothing changed).

## Acceptance Criteria
- ✅ AC-1: the Appendix A.3 bytes are stored exactly, under organisation, policy `id` and the SHA-256 of the bytes (checked against an independent SHA-256), with one `published` record carrying `sub` and the clock's time.
- ✅ AC-2: identical bytes again (other `sub`) → "already stored" with the existing version; still one version, one record.
- ✅ AC-3: a compact copy and a copy with a trailing line break of version `"3"` → version conflict naming the stored digest; nothing written.
- ✅ AC-4: invalid JSON (`JSON_SYNTAX`), duplicate member (`DUPLICATE_MEMBER`), missing `trustedIssuers` (`MISSING_MEMBER` at `""`), unknown member (`UNKNOWN_MEMBER` at `/x`), `RS256` (`INVALID_ENUM_VALUE` at the key's `algorithm`), issuer without `allowedDefinitions` (`MISSING_MEMBER`); two faults give two violations at once; nothing written.
- ✅ AC-5: `requiredExtensions` → `UNSUPPORTED_EXTENSION`; `allowNoCredentialStatus` without declaration → `UNDECLARED_EXTENSION`; nothing written.
- ✅ AC-6: 16,777,217 bytes that are not JSON → "too large" (not a JSON error), so they were not parsed; exactly 16,777,216 bytes are parsed.
- ✅ AC-7: empty or 256-character organisation or `sub`, and `erased:…` as `sub` are refused; 255 characters (also outside the BMP) are accepted.
- ✅ AC-8: `generated` versions get a `generated` record; duplicates and invalid bytes follow the same rules.
- ✅ AC-9: five rounds of two concurrent threads: different bytes with the same `version` → one added, one conflict; identical bytes → one added, one "already stored"; 10 versions, 10 records in the end.
- ✅ AC-10: two organisations with identical bytes each get their own version and record and see only their own.
- ✅ AC-11: reading, retiring and diffing another organisation's version (by digest and by `version`) answers exactly like a version that exists nowhere.
- ✅ AC-12: the list groups by policy `id` in publication order, with `version`, digest, size, kind, time, `sub` and the retirement's time and `sub`.
- ✅ AC-13: reading by `id` + digest and by `id` + `version` returns the bytes byte for byte.
- ✅ AC-14: `"3"`, `"10"`, `"4"` → `"4"`; after retiring `"4"` → `"10"`; all retired or unknown policy → none.
- ✅ AC-15: the authorized set holds `id` + digest of every version not retired, nothing of other organisations; empty without versions.
- ✅ AC-16: retiring removes the version from the authorized set; it stays listed and readable with unchanged bytes and digest; a `retired` record with `sub` and time is written.
- ✅ AC-17: retiring again → "already retired", no record.
- ✅ AC-18: re-adding retired bytes (as published or generated) is refused as retired; nothing written.
- ✅ AC-19: two store instances on one database: a retirement on one is seen by the next authorized-set read on both.
- ✅ AC-20: with the `retired` record forced to fail (test trigger), the version stays not retired and no record exists.
- ✅ AC-21: issuers added/removed, keys added/removed/changed, a definition with a new digest shown as "digest changed", definitions and methods added/removed, `version` and `maxAssessmentAgeSeconds` old → new; setting or dropping `allowedMethods` is shown against "not set".
- ✅ AC-22: reordered members, issuers, keys, definitions and methods plus other formatting → "no change in content", digests not equal; identical bytes → digests equal.
- ✅ AC-23: omitted vs. stated `allowedCoverage` `["complete"]` and `evidenceAccess` `summary` → no change; a value coming from a default is marked `SPECIFICATION_DEFAULT` (off-core 0.2.0 accepts only the default values, so the marking is tested on the setting comparison directly).
- ✅ AC-24: different policy `id`s are compared, marked as different policies, with an `id` entry.
- ✅ AC-25: an invalid candidate gives its violations and no diff (also for the old side and for oversized bytes).
- ✅ AC-26: the diff type holds only both ids, both digests and the changes; change kinds are ADDED, REMOVED, CHANGED, DIGEST_CHANGED.
- ✅ AC-27: records of S in two organisations (published, generated, retired) all carry one `erased:<uuid>`; S is gone, another `sub` untouched, digests and retired state unchanged; output and log line show pseudonym and counts and never S; exit 0.
- ✅ AC-28: `--json` prints `{"pseudonym":…,"recordsChanged":…,"organisations":…}` in this order; the members are documented in the help.
- ✅ AC-29: an unknown `sub` → "nothing changed", `pseudonym` `null`, exit 0.
- ✅ AC-30: missing `--sub`, empty, 256 characters, `erased:…` → exit 2 with a message on stderr, even with settings pointing to a closed port (so no connection was tried); missing settings → exit 2.
- ✅ AC-31: unreachable database → exit 1; a statement failing on its second row (test trigger) → exit 1 and all three records still carry S.
- ✅ AC-32: after pseudonymising, a new addition by S carries S; the earlier records keep the pseudonym.
- ✅ AC-33: reads only `OVA_DATABASE_URL`, `OVA_DATABASE_USER`, `OVA_DATABASE_PASSWORD_FILE`; runs from the runnable JAR (checked by hand) and, as the image's entry point is the same JAR, as `docker run … pseudonymise`; the help lists the exit codes and one example.
- ✅ AC-34: on an empty database `ova migrate` applies one migration and creates `policy_version` and `policy_change`; a second run applies nothing.

## Edge Cases
- ✅ EC-1: same bytes in two organisations; retiring one leaves the other's authorized set unchanged.
- ✅ EC-2: `"3"`/`"03"` and `"v1"`/`"V1"` are four versions.
- ✅ EC-3: a trailing line break gives another digest and a version conflict.
- ✅ EC-4: a second policy `id` is listed separately.
- ✅ EC-5: all versions retired → empty authorized set.
- ✅ EC-6: a set read before a retirement keeps the version; later reads do not.
- ✅ EC-7: unreachable database → "store unavailable" for every operation; a failing change record leaves no version behind.
- ✅ EC-8: a second `pseudonymise` run finds nothing.
- ✅ EC-9: `alice` and `Alice` are different `sub`s.

## Bugs
- None open. Found and fixed during QA: database errors were chained as the cause of "store unavailable", and JDBI's messages contain the bound values (policy bytes, `sub`). The error now keeps only the SQL state.

## Security
- Organisations: every query filters by organisation; another organisation's version is "not found" (AC-11). There is no cross-organisation read except `ova pseudonymise`, which is an operator command.
- SQL injection: all values are bound parameters; only fixed column names are put into SQL.
- No content in errors: refusals carry pointer + code (off-core's messages, which can quote content, are dropped), digests and sizes; "store unavailable" carries only the SQL state; `ova pseudonymise` never prints the `sub` or the database error.
- Key material: tests use the public keys of the specification example and P-256 public keys generated at test time; no private keys committed; gitleaks clean.

## Automated Tests
- Unit and integration (JUnit 5, embedded PostgreSQL): core 49 tests (line coverage 98 %, branch 98 %, gate 90/85), server 32 tests; `./mvnw -B spotless:check` and `./mvnw -B verify` green.
- E2E: no HTTP surface in this feature (the API comes with PROJ-5).

## Screenshots
None: the OVA has no user interface; this feature adds a store and a CLI command.
