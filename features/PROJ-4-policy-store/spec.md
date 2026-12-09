# PROJ-4: Trust Policy Store

**Status:** Planned
**Type:** Product
**Created:** 2026-12-09

## Dependencies
- PROJ-2 (CI and test environment): `ova migrate`, the database settings and embedded PostgreSQL in tests
- `org.open-fitness-framework:off-core` 0.2.0 on Maven Central (released 2026-12-08): `TrustPolicy` validation and SHA-256 byte digests

## User Stories
- As a policy administrator I want to add a new version of my organisation's trust policy, checked against the specification, so that evaluations can pin it.
- As a policy administrator I want to see what changed between two versions, or between a stored version and a draft, so that I know what I am about to publish.
- As a policy administrator I want to retire a version whose key has leaked so that no evaluation can use it any more.
- As the evaluation (PROJ-6, PROJ-7) I need an organisation's authorized policies and their exact bytes so that off-core can authorize and read the pinned policy.
- As an operator I want to pseudonymise a person's `sub` on request so that GDPR erasure requests need no hand-written SQL and change no policy.
- As a member of another organisation I can neither see nor use these policies.

## Out of Scope
- The HTTP API for listing, reading, diffing, publishing and retiring (PROJ-5).
- The `ova policy` commands: import, validate, diff, publish (PROJ-9).
- Drafts from JWKS URLs and the OFC issuer directory (PROJ-8).
- Generating open-trust policies (PROJ-12). The store already records the kind `generated`; PROJ-12 creates such versions.
- Reinstating a retired version.
- Deleting versions, or an organisation's whole store (e.g. when a customer leaves a platform): a later feature if needed.
- Free-text notes on change records.
- Labels in the diff that judge a change ("widens trust", "narrows trust").
- Reads across organisations, and any registry of organisations: an organisation exists when it has its first version.
- Any order of `version` values.
- A command that loads a policy file into an organisation's store.
- The JSON log format and event catalogue (PROJ-13).

## Acceptance Criteria

### Adding a version
- [ ] AC-1: Given an organisation without versions, when the bytes of the specification's example policy (Appendix A.3) are added for it as `published` by `sub` S, then the store holds exactly those bytes under the organisation, the policy `id` and the SHA-256 digest of the bytes (Section 4.3: a byte digest, not a JCS digest), and one change record with action `published`, `sub` S and the time from the OVA's clock.
- [ ] AC-2: Given a stored version that is not retired, when the identical bytes are added again for the same organisation (by any `sub`), then nothing is added, the existing version is returned as already stored, and no change record is written.
- [ ] AC-3: Given version `"3"` of policy P is stored for an organisation, when other bytes with policy `id` P and `version` `"3"` are added for it (including a pretty-printed copy of the same JSON), then the addition is refused as a version conflict that names the stored digest, and nothing is written.
- [ ] AC-4: Given bytes that off-core 0.2.0 does not accept as a `TrustPolicy` (e.g. invalid JSON, a duplicate member, a missing `trustedIssuers`, an unknown member, a key with `algorithm` `RS256`, an issuer without `allowedDefinitions`), when they are added, then the addition is refused with all violations at once, each with its JSON pointer and off-core's code, and nothing is written.
- [ ] AC-5: Given a policy that declares an extension in `requiredExtensions`, when it is added, then it is refused with `UNSUPPORTED_EXTENSION`; given a policy with an extension member but no declaration (e.g. E4's `allowNoCredentialStatus`), then it is refused with `UNDECLARED_EXTENSION`, as off-core 0.2.0 reports it. In both cases nothing is written.
- [ ] AC-6: Given bytes longer than 16 MiB (16,777,216 bytes), when they are added, then they are refused as too large before they are read as JSON, and nothing is written.
- [ ] AC-7: Given an organisation or a `sub` that is empty or longer than 255 characters, or a `sub` that starts with `erased:`, when a version is added with it, then the addition is refused, and nothing is written.
- [ ] AC-8: Given a version is added as `generated` by `sub` S, then its change record has action `generated` and `sub` S; every other rule of this section applies to it unchanged.
- [ ] AC-9: Given two concurrent additions for the same organisation with the same policy `id` and `version` but different bytes, then exactly one is stored and the other is refused as a version conflict; given two concurrent additions of identical bytes, then exactly one version and one change record exist.

### Organisations
- [ ] AC-10: Given organisations A and B each add identical bytes, then each has its own version with its own change record, and each sees only its own.
- [ ] AC-11: Given a version stored for organisation B, when organisation A reads it, retires it or uses it in a diff (by policy `id` + digest or by policy `id` + `version`), then the answer is "not found", identical to the answer for a version that exists nowhere.

### Reading
- [ ] AC-12: Given an organisation's stored versions, when its policies are listed, then the list shows each policy `id` with its versions in publication order, each with `version`, digest, size in bytes, kind (`published` or `generated`), time added, the `sub` that added it, and whether it is retired (with the time and the `sub` of the retirement).
- [ ] AC-13: Given a stored version, when it is read by policy `id` + digest or by policy `id` + `version`, then the stored bytes are returned byte for byte.
- [ ] AC-14: Given versions `"3"`, `"10"` and `"4"` of a policy were added in that order and none is retired, when the newest version is asked for, then it is `"4"`; given the policy is unknown or all its versions are retired, then there is none.
- [ ] AC-15: Given an organisation, when its authorized set is asked for, then it contains the policy `id` and digest of every version of every policy of that organisation that is not retired, and nothing else; an organisation without versions gets an empty set.

### Retiring a version
- [ ] AC-16: Given a stored version, when `sub` S retires it, then it leaves the organisation's authorized set, stays listed and readable marked as retired, its bytes and digest do not change, and a second change record with action `retired`, `sub` S and the time is written.
- [ ] AC-17: Given a retired version, when it is retired again, then nothing changes, no change record is written, and the answer says it was already retired.
- [ ] AC-18: Given a retired version, when its identical bytes are added again, then the addition is refused because the version is retired, and nothing is written.
- [ ] AC-19: Given two OVA instances share one database, when one instance retires a version, then the authorized set read afterwards on either instance no longer contains it.
- [ ] AC-20: Given a retirement fails part-way (e.g. the database connection drops), then the version is either retired with its `retired` record, or neither.

### Diff
- [ ] AC-21: Given two valid policies (two stored versions of the organisation, or a stored version and a candidate that is not stored), when they are diffed, then the result lists every change as one entry with its location, old value and new value, as follows:
  - `id` and `version` of the policy;
  - issuers, matched by `issuer`: added, removed or changed;
  - within a changed issuer, keys matched by key `id`: added, removed or changed (same `id`, different `algorithm` or public key);
  - within a changed issuer, `allowedDefinitions` matched by `id` + digest: added or removed, with a removed and an added entry of the same `id` shown together as "digest changed";
  - `allowedMethods` (added or removed), `maxAssessmentAgeSeconds`, `allowedCoverage` and `evidenceAccess` (old → new).
- [ ] AC-22: Given two policies that differ only in formatting, member order or array order, when they are diffed, then the result says "no change in content" and whether the digests are equal; given identical bytes, then it says "no change in content" with equal digests.
- [ ] AC-23: Given one policy omits `allowedCoverage` and the other has `["complete"]` (or one omits `evidenceAccess` and the other has `summary`), when they are diffed, then this is not a change; where a value shown in the result comes from the specification's default, the entry says so.
- [ ] AC-24: Given two policies with different `id`s, when they are diffed, then they are compared like any two policies and the result marks them as different policies.
- [ ] AC-25: Given a candidate that off-core does not accept as a `TrustPolicy`, when it is diffed, then the result is its violations as in AC-4, and no diff.
- [ ] AC-26: Given any diff, then it contains no retired state, no change records and no label that judges a change (such as "widens trust" or "narrows trust").

### Pseudonymising a `sub`
- [ ] AC-27: Given change records of `sub` S in two organisations (actions `published`, `generated` and `retired`), when `ova pseudonymise --sub S` runs, then every one of them carries one and the same new pseudonym `erased:<uuid>` (a random UUID), no record carries S any more, and no policy bytes, digest or retired state change. The command prints the pseudonym, the number of records changed and the number of organisations concerned, and exits `0`. Neither its output nor its log line contains S.
- [ ] AC-28: Given `--json`, then the command prints the same result as one JSON object with stable members, documented in its help.
- [ ] AC-29: Given a `sub` that occurs in no change record, when `ova pseudonymise --sub` runs for it, then nothing changes, the command says so and exits `0`.
- [ ] AC-30: Given a missing `--sub`, or a `sub` that is empty, longer than 255 characters or starts with `erased:`, when the command runs, then it exits `2` with a message on stderr before it connects to the database.
- [ ] AC-31: Given the database is unreachable, or a statement fails part-way, when the command runs, then no record has changed and it exits `1`.
- [ ] AC-32: Given S was pseudonymised, when S later adds or retires a version, then the new record carries S and the earlier records keep the pseudonym.
- [ ] AC-33: Given the command, then it needs only the database settings that `ova migrate` reads, runs from the image and from the runnable JAR, and its help lists its exit codes with one example.

### Database
- [ ] AC-34: Given an empty database, when `ova migrate` runs, then the store exists and every criterion above holds against it; when `ova migrate` runs again, it applies nothing.

## Edge Cases
- EC-1: Two organisations use the same policy `id`, or even identical bytes → independent versions; one organisation retiring its version leaves the other's untouched.
- EC-2: `version` values `"3"` and `"03"`, or values that differ only in case → different values; they are compared exactly.
- EC-3: Bytes that differ from a stored version only by a trailing line break → a different digest; with the same `version` it is a version conflict (AC-3).
- EC-4: A policy whose `id` changes between two uploads → two different policies, listed separately.
- EC-5: Every version of an organisation is retired → its authorized set is empty (AC-15). What an evaluation does with an empty set is PROJ-7's (`POLICY_UNAVAILABLE`).
- EC-6: An authorized set read before a retirement → the retirement does not change the set already returned; every read that starts afterwards no longer contains the version (AC-19).
- EC-7: The database is unavailable while adding, retiring or reading → a clear "store unavailable" error, nothing half-written: a version is never stored without its change record.
- EC-8: `ova pseudonymise` runs twice for the same `sub` → the second run finds nothing (AC-29).
- EC-9: `sub` values that differ only in case → different `sub`s; they are compared exactly.

## Technical Requirements
- off-core 0.2.0 from Maven Central (`off-core.version` in the parent POM): `TrustPolicy` reading and validation, violations and their codes, SHA-256 digests. The OVA adds no policy rule of its own.
- Storage in PostgreSQL through the first Flyway migration in `off-evaluator-core`, applied only by `ova migrate`; tests on embedded PostgreSQL.
- Several instances share the store: the rules of AC-3, AC-9 and AC-19 hold through the database, not only in one instance's memory.
- A version and its first change record are written together, and so are a retirement and its record.
- The clock and the pseudonym's random UUID are injected, so that tests are deterministic.
- The core knows no HTTP; `ova pseudonymise` lives in the server module next to `ova migrate`. Its exit codes follow `ova migrate`: `0` done or nothing to do, `1` database or transaction failure, `2` invalid input.
- Refusals and errors name pointers, codes and digests; they quote no policy content. Until PROJ-13, the command writes its log line to stderr, as `ova migrate` does.
- The factory writes the runbook "Erasure of a `sub`" in `docs/operations.md` (section 10, placeholder for PROJ-4).

## Open Questions
- [ ] Should the evaluation record say that a pinned policy was retired, rather than only `POLICY_UNAVAILABLE`? To be decided in PROJ-7; the store can tell "retired" from "not found" for the organisation's own versions.

## Product Decisions
- Scope: the store, adding, reading, retiring, the diff and `ova pseudonymise`, without HTTP or `ova policy` commands; the first callers come with PROJ-5 (2026-12-09).
- Identity: organisation + policy `id` + byte digest. Identical bytes again are a no-op, so retries are harmless; the same `version` with other bytes is refused, because Section 8.2 calls `version` immutable. `version` values are opaque; the store's order is publication order (2026-12-09).
- Validation: exactly off-core's `TrustPolicy` rules, all violations at once; extensions refused (v1 is core-only); 16 MiB per version, the same limit off-core applies to every artifact, so anything stored can be evaluated; organisation and `sub` 1 to 255 characters; no `erased:` `sub` (2026-12-09).
- Change records: one per addition (`published` or `generated`) and one per retirement (`retired`), with `sub` and time; no free-text note, because it would be the one place personal data beyond the `sub` could enter the store (2026-12-09).
- Reading: list, read by `id` + digest or `id` + `version`, newest version, authorized set; another organisation's version is "not found", so nothing leaks between organisations; no reads across organisations (2026-12-09).
- Retiring is added now, not later: after a key leak, a version that still contains the key must not stay pinnable for anyone in the organisation. Retiring is permanent (a mistake is fixed by publishing the same content under a new `version`); re-runs of decisions under a retired version end with `POLICY_UNAVAILABLE`. The PRD's "kept indefinitely, so that earlier decisions stay reproducible" now reads "unless a policy administrator retired the version" (2026-12-09).
- Diff: by meaning, on any two valid policies, with effective values for defaults; no judging labels, following the stack rule that nothing may imply trust beyond the decision (2026-12-09).
- Pseudonymisation: one command across all organisations, because an erasure request concerns a person, not an organisation; one random pseudonym `erased:<uuid>` per run, as in the OFC; no mapping kept by the OVA (2026-12-09).
