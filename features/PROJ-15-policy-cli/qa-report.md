# QA Report: PROJ-15 Policy CLI (#40)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-10 · **Commit:** the head of `factory/40`

## Result
**Production-ready:** Yes
- Acceptance criteria: 27 of 27 covered; 26 verified locally, AC-26 (E2E in CI) runs in the PR's CI run
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: results on stdout, messages on stderr prefixed with the command; every `ova policy` command's help has its options, exit codes and an example (`PolicyOfflineCommandTest.theHelpListsOptionsExitCodesAndAnExample`). Runs from the JAR (checked by hand) and from the image (the E2E tests run the CLI with `docker run` and a mounted folder).
- ✅ AC-2: `ova --help` lists `policy` and exit code `3`.
- ✅ AC-3: the same core reading as `PolicyStore.add` (16 MiB, then off-core `TrustPolicy`), via the new `PolicyCheck`; `UNDECLARED_EXTENSION` and `UNSUPPORTED_EXTENSION` tested; a file over 16 MiB is invalid with the code `POLICY_TOO_LARGE`.
- ✅ AC-4: valid files with `id`, `version`, SHA-256; invalid ones with every violation (pointer, code, byte position, line, column for syntax errors).
- ✅ AC-5: `--definitions` or `OVA_DEFINITIONS_DIR` (PROJ-7's reader) gives `DEFINITION_NOT_SUPPORTED` notes with issuer and definition; a refused or missing folder exits `2`.
- ✅ AC-6: `--json` gives one array in argument order with `file`, `valid`, `id`, `version`, `digest` (`null` when invalid), `violations`, `notes`.
- ✅ AC-7: exit `0` / `1` / `2` tested.
- ✅ AC-8: PROJ-4's diff as text: ids, digests, one line per change (kind, location, old and new value) or "No change in content".
- ✅ AC-9: `diff --json` is the API's JSON writer (`PolicyJson.diff`).
- ✅ AC-10: exit `0` with or without changes; an invalid file shows its violations and exits `1`; usage errors exit `2`, including any count of files other than exactly two (`<old> <new>`, fixed after acceptance round 1).
- ✅ AC-11: `validate` and `diff` only read files; tested with an unreachable database URL and API URL set.
- ✅ AC-12: base URL checks (absolute, ending in `/`, no user information, query or fragment, `https`, `http` only for `localhost` and loopback literals), option before variable; problems exit `2` naming the setting.
- ✅ AC-13: token only from `--token-file` / `OVA_API_TOKEN_FILE`; one trailing `\n` or `\r\n` removed; missing, unreadable, empty files exit `2`; every test checks that the token is not in any output.
- ✅ AC-14: `--ca-file` / `OVA_API_CA_FILE` adds PEM CAs to the default ones (tested against an HTTPS stand-in with a CA generated at test time); a file without a certificate exits `2`.
- ✅ AC-15: 10 s connect, 60 s per call (timeout tested with a shortened limit), redirects not followed.
- ✅ AC-16: problems print title, detail, `issues`, `violations`, stored digest and `Retry-After`; exit `1`.
- ✅ AC-17: refused connection, unknown host, TLS failure, timeout, redirect, other content type, unreadable JSON exit `3`, the message names the base URL only.
- ✅ AC-18: request bytes sent unchanged with `Content-Type: application/json` to `<api>v1/policies/drafts`.
- ✅ AC-19: `policy` written with two-space indentation and one trailing line break, replacing a file; notes and diff (or "no base") shown.
- ✅ AC-20: `--json` prints the whole answer, `--out` optional; without `--json` a missing `--out` exits `2` before sending.
- ✅ AC-21: against a real `ova serve` in-process (`PolicyServeRoundTripTest`): draft → `--out` → `validate` accepts it → `publish` publishes it unchanged (same digest) → again "already stored".
- ✅ AC-22: file bytes sent unchanged to `<api>v1/policies`.
- ✅ AC-23: "published" for `201`, "already stored" for `200`, with id, version, digest, kind and time added.
- ✅ AC-24: `--json` adds `created`.
- ✅ AC-25: a file over 16 MiB exits `2`; nothing is sent.
- ⏳ AC-26: `PolicyCliE2eTest` covers every listed case against the test environment; it runs in the PR's CI (no Docker daemon in the factory container). Equivalent paths are covered in-process by `PolicyServeRoundTripTest` (incl. `403`) and `PolicyApiCommandTest`.
- ✅ AC-27: offline tests cover valid and invalid files, syntax error position, undeclared extension, `DEFINITION_NOT_SUPPORTED`, every diff kind, no change and the `--json` outputs.

## Edge Cases
- ✅ EC-1: the same file twice is reported twice, in order.
- ✅ EC-2: different `id`s are compared and marked "no, different policies", exit `0`.
- ✅ EC-3: a file with itself: "No change in content", digests equal.
- ✅ EC-4: `--out` in a missing folder exits `2` before sending.
- ✅ EC-5: notes without a diff: notes shown, "Diff: no base".
- ✅ EC-6: a token file ending in `\r\n` is sent without it.
- ✅ EC-7: `503` with `Retry-After` is printed with its value, exit `1`, one request only.
- ✅ EC-8: `--api` without trailing `/` exits `2`, naming `--api` (or `OVA_API_URL`).

## Bugs
- Fixed (acceptance round 1, F-1): `ova policy diff` accepted a repeatable file pair, compared only the first pair and exited `0`. It now takes exactly `<old> <new>`; 0, 1, 3 or 4 files exit `2` with "give exactly two files, the old and the new policy" before any file is read (test `diffTakesExactlyTwoFiles`).

## Security
- The token never appears in output: messages name only the base URL (which may not hold user information or a query), transport failures by their kind, never an exception message; the token file must hold printable ASCII only (no header injection).
- No new server endpoint; `draft` and `publish` use the existing endpoints with their sign-in and role checks.
- Test keys, CA and tokens are generated at test time; nothing key-like is committed.

## Automated Tests
- Unit/integration (server): `PolicyOfflineCommandTest` (17), `PolicyApiCommandTest` (24), `PolicyServeRoundTripTest` (1); core: `PolicyCheckTest` (5). `./mvnw -B verify` green incl. coverage gates.
- E2E: `PolicyCliE2eTest` (7), runs in CI against the image and `deploy/compose.test.yml`.

## Screenshots
- None: command line only, no visible interface.
