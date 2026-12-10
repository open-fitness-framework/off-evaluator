# PROJ-15: Policy CLI

**Status:** Planned
**Type:** Product
**Created:** 2026-12-10

## Dependencies
- PROJ-4 (trust policy store): the rules for adding a version (off-core's `TrustPolicy` rules, `UNSUPPORTED_EXTENSION`, `UNDECLARED_EXTENSION`, 16 MiB) and the diff
- PROJ-5 (gateway authentication and policy API): `POST /v1/policies`, its answers and problem details
- PROJ-8 (policy drafts): `POST /v1/policies/drafts`, its request, answer, notes and problems; the note `DEFINITION_NOT_SUPPORTED`
- PROJ-7 (evaluation): the definitions folder rules (`OVA_DEFINITIONS_DIR`)
- PROJ-9 (CLI evaluation): the `ova` command conventions and the exit code list of `ova --help`, which this feature extends
- PROJ-2 (CI and test environment): the E2E run with the gateway keys generated at test time

## User Stories
- As a policy administrator who keeps trust policies as code I want to check a policy file and compare two versions on my machine, without a running OVA, so that a mistake shows up before review.
- As a policy administrator I want to build the next version from a draft request kept in git and get the policy as a file, with its notes and diff, so that the change can be reviewed like code.
- As a policy administrator or a machine account in CI I want to publish a reviewed policy file to the OVA with my token so that evaluations can pin it, with the same permissions and change record as in `off-ui`.

## Out of Scope
- Retiring, listing and reading versions through the CLI (the API and `off-ui` cover them).
- Building drafts on the user's machine or fetching JWKS from it: drafts are built by the OVA (PROJ-8).
- Writing to the policy store's database directly; publishing goes through the API only.
- Signing in to the gateway or obtaining a token: the token comes from a file.
- A dry run of publishing (the diff and the draft show the change).

## Acceptance Criteria

### Common rules
- [ ] AC-1: Given any `ova policy` command, then results go to stdout and messages to stderr; it runs from the image (files from a mounted folder) and from the runnable JAR; its help lists every option with one line each, its exit codes and one example.
- [ ] AC-2: Given `ova --help`, then it lists the `policy` commands and the exit code `3` ("the OVA could not be reached") beside the existing ones.

### `ova policy validate`
- [ ] AC-3: Given `ova policy validate <file> [<file>]…`, then each file is checked by the rules adding a version applies, except the store's own (version conflict, retired): off-core's `TrustPolicy` rules including `UNSUPPORTED_EXTENSION` and `UNDECLARED_EXTENSION`, and at most 16 MiB.
- [ ] AC-4: Given a valid file, then the output names it as valid with its `id`, `version` and SHA-256; given an invalid one, then the output lists every violation with pointer and code, and for JSON syntax errors the position in the bytes, as `POLICY_INVALID` does in PROJ-5.
- [ ] AC-5: Given `--definitions <dir>`, or else `OVA_DEFINITIONS_DIR`, then the folder is read by PROJ-7's rules and each valid file gets the note `DEFINITION_NOT_SUPPORTED` for every allowed definition the folder does not hold (with the issuer and the definition), as in PROJ-8; notes never make a file invalid. A folder PROJ-7 would refuse exits `2`.
- [ ] AC-6: Given `--json`, then stdout holds one JSON array with one object per file, in argument order: `file`, `valid`, `id`, `version` and `digest` (each `null` when the file is invalid), `violations` and `notes`.
- [ ] AC-7: Given validation, then the exit code is `0` when every file is valid (with or without notes), `1` when at least one is invalid, and `2` for a usage error (no file, a missing or unreadable file, a bad definitions folder).

### `ova policy diff`
- [ ] AC-8: Given `ova policy diff <old> <new>`, then the output is PROJ-4's diff of the two files: whether their `id`s are the same, whether their digests are equal, and one entry per change with its kind, location, old value and new value, or "no change in content".
- [ ] AC-9: Given `--json`, then stdout holds the diff as the same JSON `GET /v1/policies/sha256/{hex}/diff` answers.
- [ ] AC-10: Given a diff, then the exit code is `0` whether or not the content changed; given a file that is not a valid policy, then its violations are shown (PROJ-4 AC-25) and the exit code is `1`; a usage error exits `2`.
- [ ] AC-11: Given `validate` or `diff`, then no database is opened and no network connection is made.

### Connecting to the OVA (`draft`, `publish`)
- [ ] AC-12: Given `--api <URL>`, or else `OVA_API_URL`, then it is the OVA's base URL: absolute, ending in `/`, without user information, query or fragment, `https`, or `http` only for `localhost` and loopback addresses; otherwise, or when neither is given, the command exits `2` and names the problem. The commands call `<api>v1/policies/drafts` and `<api>v1/policies`.
- [ ] AC-13: Given `--token-file <file>`, or else `OVA_API_TOKEN_FILE`, then the file's content, with one trailing line break removed, is sent as `Authorization: Bearer <token>`; a missing, unreadable or empty file exits `2`. There is no option or variable that takes the token itself, and the token never appears in output, messages or error texts.
- [ ] AC-14: Given `--ca-file <file>`, or else `OVA_API_CA_FILE`, then its PEM certificates are trusted for the connection in addition to the default ones; a file that holds no certificate exits `2`.
- [ ] AC-15: Given a call, then connecting has at most 10 seconds and the whole call at most 60 seconds; a redirect is not followed.
- [ ] AC-16: Given the OVA answers with a problem (`application/problem+json`, any `4xx` or `5xx`), then the command prints its `title` and `detail`, every `issues` entry for `DRAFT_FAILED`, every `violations` entry for `DRAFT_REQUEST_INVALID` and `POLICY_INVALID`, and the stored digest for `VERSION_CONFLICT`, and exits `1`.
- [ ] AC-17: Given the OVA cannot be reached (connection refused, DNS, TLS, timeout) or answers something that is not the API's answer (a redirect, another content type, unreadable JSON), then the command says so without the token or a query string and exits `3`.

### `ova policy draft`
- [ ] AC-18: Given `ova policy draft --request <file> --out <file>`, then the request file's bytes are sent unchanged as the body of `POST <api>v1/policies/drafts` with `Content-Type: application/json`.
- [ ] AC-19: Given a `200` answer, then the `policy` member is written to `--out` as JSON with two-space indentation and one trailing line break, replacing an existing file; without `--json`, stdout shows the notes (issuer, code, and `kid`, `position` or definition) and the diff readable by a person (or "no base" without one); the exit code is `0`.
- [ ] AC-20: Given `--json`, then stdout holds the whole answer (`policy`, `notes`, `diff`) as JSON, and `--out` is optional; without `--json`, a missing `--out` exits `2` before anything is sent.
- [ ] AC-21: Given the file written by `--out`, then `ova policy validate` accepts it and `ova policy publish` publishes it unchanged.

### `ova policy publish`
- [ ] AC-22: Given `ova policy publish <file>`, then the file's bytes are sent unchanged as the body of `POST <api>v1/policies` with `Content-Type: application/json`.
- [ ] AC-23: Given `201`, then the output says "published" with the version's `id`, `version`, digest, kind and time added; given `200`, then it says "already stored" with the same fields; both exit `0`.
- [ ] AC-24: Given `--json`, then stdout holds the API's metadata of the version with an added member `created` (`true` for `201`, `false` for `200`).
- [ ] AC-25: Given a file larger than 16 MiB, then the command exits `2` before anything is sent.

### Tests
- [ ] AC-26: Given the E2E tests in CI, with gateway keys generated at test time, then they run `ova policy draft` (with issuer keys served by the E2E run, as in PROJ-8's E2E tests) and `ova policy publish` against the test environment and cover: a draft written to `--out` and published unchanged; publishing the same file again ("already stored"); `VERSION_CONFLICT`; an invalid policy (`POLICY_INVALID`); `DRAFT_FAILED`; a token without `ova:policy-admin` (`403`, exit `1`); a wrong token (`401`, exit `1`); an unreachable `--api` (exit `3`). No token or private key is committed.
- [ ] AC-27: Given the offline commands' tests, then they cover valid and invalid files (including a JSON syntax error with its position and an undeclared extension), the `DEFINITION_NOT_SUPPORTED` note, a diff with every change kind and one without changes, and the `--json` outputs.

## Edge Cases
- EC-1: `ova policy validate` with the same file twice → reported twice, in argument order.
- EC-2: `ova policy diff` of two policies with different `id`s → compared and marked as different policies (PROJ-4 AC-24), exit `0`.
- EC-3: `ova policy diff` of a file with itself → "no change in content", digests equal.
- EC-4: `--out` names a folder that does not exist → exit `2` before anything is sent.
- EC-5: The draft answer has notes but no diff (no base) → the notes are shown and "no base" is said; exit `0`.
- EC-6: The token file has Windows line endings → one trailing `\r\n` is removed as well.
- EC-7: The OVA answers `503 STORE_UNAVAILABLE` with `Retry-After` → printed with its `Retry-After` value, exit `1`; the command does not retry.
- EC-8: `--api` without a trailing `/` → exit `2`, naming the setting.

## Technical Requirements (optional)
- `validate` and `diff` use the core's policy rules and diff (PROJ-4), the same code the API uses; `draft` and `publish` are thin clients of the API and build or check nothing themselves beyond the size limit.
- New settings read by the CLI only: `OVA_API_URL`, `OVA_API_TOKEN_FILE`, `OVA_API_CA_FILE`; `docs/operations.md` lists them as CLI settings, not server settings.

## Open Questions
- [ ] _none_

## Product Decisions
- Offline commands (`validate`, `diff`) for policies as code; `draft` and `publish` through a running OVA's API, so drafting has one implementation with the deployment's fetch controls, OFC and definitions, and publishing has the same sign-in, role and change record as `off-ui`; no direct database writes (2026-12-10).
- `import` is named `draft`, after PROJ-8's endpoint (2026-12-10).
- The token comes only from a file (`--token-file` or `OVA_API_TOKEN_FILE`), never from an option or variable holding it, so it does not end up in the process list or a shell history (2026-12-10).
- A shown result is not a failure: `validate` exits `1` only for an invalid file, `diff` exits `0` with or without changes; for API calls `1` means the OVA refused, `3` that it could not be reached, `2` a usage error (2026-12-10).
- The drafted policy is written as indented JSON with a trailing line break, for reviewing in git; its digest is that of the file as published (2026-12-10).
- Retiring and listing stay in the API and `off-ui` for now (2026-12-10).
