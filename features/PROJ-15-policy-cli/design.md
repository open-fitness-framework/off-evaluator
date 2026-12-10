# Design: PROJ-15 Policy CLI

**Spec:** [spec.md](spec.md)

## A) Components
```
ova (existing command line, off-evaluator-server)
+-- policy                     new command group; help lists the four commands
|   +-- validate               offline: checks policy files with the store's rules for adding a version
|   +-- diff                   offline: PROJ-4's diff of two policy files
|   +-- draft                  online: sends a draft request to POST <api>v1/policies/drafts
|   +-- publish                online: sends a policy file to POST <api>v1/policies
+-- shared parts of the policy commands
    +-- policy texts           the readable output: violations, notes, diff, version metadata, problems
    +-- connection settings    --api / OVA_API_URL, --token-file / OVA_API_TOKEN_FILE, --ca-file / OVA_API_CA_FILE
    +-- API client             one call: send bytes, read the answer, sort it into "answer", "problem" or "unreachable"

off-evaluator-core
+-- policy check (new)         one public entry for "would the store accept these bytes as a version":
                               16 MiB, off-core's TrustPolicy rules (incl. UNSUPPORTED_ / UNDECLARED_EXTENSION),
                               id, version and SHA-256; DEFINITION_NOT_SUPPORTED notes from the supported definitions
```

## B) Data Model
Nothing is stored. The commands read files and print results:
- **validate result per file:** file name, valid or not, `id`, `version`, digest (SHA-256 of the exact bytes), violations (pointer, code, byte position for syntax errors), notes (issuer, code, definition).
- **diff:** exactly PROJ-4's diff, in the JSON form the API's diff endpoint uses.
- **draft:** writes the `policy` member of the answer to the `--out` file (two-space indentation, one trailing line break).
- **publish:** prints the API's metadata of the stored version, plus `created`.

## C) Technical Decisions
- **One set of policy rules:** `validate` and `diff` call the same core code the store and the API use (the policy reading behind `PolicyStore.add` and `PolicyDiffer`), so a file the CLI calls valid is a file the store accepts (apart from the store's own rules: version conflict, retired version).
- **The same JSON as the API:** `diff --json`, `draft --json` and the violation lists reuse the API's JSON writers, so the CLI's JSON is the API's JSON.
- **Notes as in drafts:** the `DEFINITION_NOT_SUPPORTED` note comes from the same supported-definitions check PROJ-8 uses; the definitions folder is read with PROJ-7's rules (the same reader `ova evaluate` and `ova serve` use).
- **Thin API client in the server module:** `draft` and `publish` send the file's bytes unchanged and only check the size first. The client uses the JDK's HTTP client with a 10 s connect timeout, a 60 s timeout per call, redirects never followed, and an extra trust store from `--ca-file` added to the default CAs. It is not the Section 13 fetcher: that fetcher is for untrusted content the OVA fetches on its own; here the user names their own OVA (often on loopback in CI, which the fetcher would block). The core stays free of networking.
- **The token only from a file:** read from `--token-file` or `OVA_API_TOKEN_FILE`, one trailing `\n` or `\r\n` removed, sent as `Authorization: Bearer`. Messages never quote the token, a URL query string or exception messages that could contain them; transport failures are described by their kind (refused, DNS, TLS, timeout).
- **Exit codes:** `0` result shown, `1` invalid file (offline) or the OVA refused (problem answer), `2` usage error (checked before anything is sent), `3` the OVA could not be reached or did not answer like the API. `ova --help` lists `3` beside the existing codes.
- **Logs to stderr:** as for `ova evaluate`, log lines of `ova policy …` go to stderr so stdout carries only results.
- **E2E through the image:** the E2E tests run `ova policy draft` and `publish` from the freshly built image (`docker run` with a mounted folder and the host network) against the test environment, which also covers "runs from the image". Locally they can run against the JAR instead (`E2E_OVA_JAR`). Tokens and issuer keys are generated at test time as in PROJ-8's E2E tests.

## D) Dependencies
- No new packages (picocli, Jackson 3 and off-core are already there; the HTTP client and TLS are the JDK's).

## E) Backend Needed?
No new server logic: `draft` and `publish` call the existing endpoints of PROJ-5 and PROJ-8.

## F) Operations
- **New dependencies → health check:** none
- **New state → `state`:** none
- **New secrets (names only):** none for the server; the CLI settings `OVA_API_URL`, `OVA_API_TOKEN_FILE`, `OVA_API_CA_FILE` are already listed in `docs/operations.md` as CLI settings
- **Feature flag:** none

## Decision Log
- **Decision:** JDK `HttpClient` for the CLI's API calls | **Alternative:** the Section 13 fetcher | **Trade-off:** the fetcher blocks loopback and private addresses and is meant for untrusted third-party content; the CLI talks to the OVA its user names, with the user's CA file. (2026-12-10)
- **Decision:** E2E runs the CLI from the built image | **Alternative:** a test dependency on the server module, run in-process | **Trade-off:** CI runs the E2E module alone (`-pl off-evaluator-e2e`) without installing the other modules; the image is what users run. (2026-12-10)
- **Decision:** a public core entry for checking policy bytes (with notes) | **Alternative:** repeat the rules in the CLI | **Trade-off:** one place for the rules, as the spec's technical requirements ask. (2026-12-10)
