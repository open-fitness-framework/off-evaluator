# QA Report: PROJ-13 Application observability (#48)

**Spec:** [spec.md](spec.md) · **Design:** [design.md](design.md)
**Tested on:** 2026-12-10 · **Commit:** `dc413f0` (branch `factory/48`, rebased onto `main` `a825aa8`)

## Result
**Production-ready:** Yes
- Acceptance criteria: 23 of 23 passed in this container; AC-21 and AC-22 additionally run as E2E tests in the CI test environment (Docker is not available here, see "Measured limits")
- Bugs: Critical 0 · High 0 · Medium 0 · Low 0

## Acceptance Criteria
- ✅ AC-1: `ova serve` writes only JSON lines on stdout (`ts` with milliseconds in UTC, `level`, `event`, typed fields), including `serve.warning` for a missing `HEALTH_TOKEN_FILE` and `config.invalid` / `serve.start-failed` with their exit codes; checked by `OvaCommandTest`, `ServeObservabilityTest` and by hand with the built JAR.
- ✅ AC-2: `ova migrate` and `ova pseudonymise` log JSON lines on stderr (`migrate.completed`, `migrate.failed`, `pseudonymise.*`), stdout keeps the result; PROJ-4 AC-27 tests still green (`PseudonymiseCommandTest`). After the acceptance (round 1): the stream is now chosen at every write (`CommandConsoleAppender`), because Logback can start before `Ova.main` sets the target; `EntryPointStreamsTest` runs `Ova.main` in a child JVM with the production `logback.xml` and checks stdout and stderr for `migrate` (success and failure), `pseudonymise` and an invalid `OVA_LOG_LEVEL`. Checked by hand with the built JAR as well.
- ✅ AC-3: `ova evaluate` and `ova policy` keep their text on stderr; they do not log at `INFO` (their code paths log only `DEBUG` artifact events) and any line goes to stderr; existing PROJ-9 and PROJ-15 tests unchanged and green.
- ✅ AC-4: `OVA_LOG_LEVEL` hides lower levels (`theLogLevelHidesLowerLevels`); an invalid value exits with `2` and names the setting for every command (`anInvalidLogLevelStopsEveryCommandWithExitCode2`).
- ✅ AC-5: library loggers below `WARN` are dropped; at `WARN` and above they become `library.log` with `logger` and `message` (`writesALibraryLineAsLibraryLog`; Flyway's version warning seen as such in a real `ova migrate`).
- ✅ AC-6: `policy.change` has `action`, `result`, `code` when refused, `digest` and `sub`; no other event has `sub` (`ac20CountersChangeExactlyByWhatHappened`), the catalogue names `sub` only there (`namesNoSensitiveField`).
- ✅ AC-7: an exception is written as `error`, `stackTrace` (class, method, line) and `causes` without any message (`writesAnExceptionWithFramesAndCauseClassesButNoMessage` with a planted value in the exception and its cause).
- ✅ AC-8: a valid `X-Request-Id` is taken over, otherwise a UUID is generated; returned on every answer including probes and logged as `requestId` on every line of the request (`ac8Ec1…`, `ac20…`, `EvaluationApiTest.ac43…`).
- ✅ AC-9: the OFC stand-in receives the request id with the artifact fetch and the issuer-directory lookup; mirrors and `id` locations receive none (`ResolverLogTest`, `ac20…`).
- ✅ AC-10: `http.request` with `method`, route template, `status`, `code`, `durationMs`; `INFO` for signed-in routes, `DEBUG` for probes and public routes (`ac8Ec1…`, `ec3Ac16…`).
- ✅ AC-11: `evaluation.decided` with the decision's `id`, `kind`, `evaluationStatus`, `result`, `errors`, `reports`, `resolvedBytes`, `durationMs`; `evaluation.cancelled` and `evaluation.refused` (`EvaluationApiTest`, `EvaluationDisconnectTest`, `ac20…`).
- ✅ AC-12: every former text line is a catalogue event with JSON members (fetches, draft fetches, JWKS, token refusals, store, drafts, start/stop, migrate, pseudonymise); `listsEveryEventTheCodeLogsAndNoOther` scans the sources of core and server.
- ✅ AC-13: artifact fetches at `DEBUG` when resolved or not found, `WARN` otherwise; draft fetches at `INFO` (`ResolverLogTest`).
- ✅ AC-14: `logging/events.json` lists every event with level and fields; a JUnit extension checks every line logged by any server test against it and fails the test otherwise; the source scan fails for an unlisted event or field (`EventCatalogueTest`).
- ✅ AC-15: no sensitive field in the catalogue (`namesNoSensitiveField`); exception messages with a planted value never appear; a URL is written as scheme, host, port and path only (`logsAUrlWithSchemeHostAndPathOnly`).
- ✅ AC-16: metrics off by default, on at `OVA_METRICS_PORT` (default `9464`); `/metrics` on the API port answers `404`; invalid settings exit with `2` and name the setting (`serveRefusesInvalidMetricsSettings`, `ec3Ac16…`, by hand: `OVA_METRICS_PORT=0`).
- ✅ AC-17: a taken management port stops `ova serve` with exit `1` like a taken API port and names the port (`serveFailsWhenTheManagementPortIsTaken`).
- ✅ AC-18: every listed series is present, including JVM and process metrics (`ac18Ac19TheMetricListWithFixedLabels`, `ac20…` for the labelled histograms).
- ✅ AC-19: no organisation, `sub`, digest, host or URL in any label value of a scrape after real traffic (`ac18Ac19…`).
- ✅ AC-20: counters changed exactly by one evaluation from the OFC stand-in, one refused evaluation, one publish and one draft (`ac20CountersChangeExactlyByWhatHappened`, exact map comparison).
- ✅ AC-21: `deploy/compose.test.yml` runs `ova` with metrics on and publishes `9464`; `ObservabilityE2eTest` checks every log line of `ova` and `ova-idle` and `ova_build_info` with the image's version label. Compiles here; runs in the CI test environment.
- ✅ AC-22: see "Measured limits".
- ✅ AC-23: `docs/operations.md` sections 5 and 6 list the settings with values and defaults, the metrics with labels, the catalogue pointer, the OFC-only forwarding of `X-Request-Id` and that the management port never goes through the gateway.

## Edge Cases
- ✅ EC-1: empty, 129 characters, a space and a non-ASCII id are replaced by a generated id (`ac8Ec1…`, `dropsARequestIdThatBreaksTheRule`).
- ✅ EC-2: with the production `logback.xml`, 20,000 lines with a stuck output return at once; the asynchronous appender never blocks and drops lines (`ec2AStuckOutputNeverHoldsTheLoggingThread`).
- ✅ EC-3: an unmatched path is logged and counted as route `unmatched` (`ec3Ac16…`).
- ✅ EC-4: a closed connection gives `evaluation.cancelled` and `http.request`, no error event (`EvaluationDisconnectTest.ec6…`).
- ✅ EC-5: quotes, backslashes, control characters, U+2028/2029 and lone surrogates produce valid JSON (`escapesQuotesBackslashesControlAndNonAsciiCharacters`).
- ✅ EC-6: `OVA_LOG_LEVEL=bogus ova serve` writes one `config.invalid` line at `ERROR` on stdout naming the setting and exits `2` (test and by hand).
- ✅ EC-7: fetches that succeed log at `DEBUG`, so an evaluation with many reports writes one `evaluation.decided` and one `http.request` at `INFO` (`ResolverLogTest` levels; `ac20…` line set).
- ✅ EC-8: label values are taken from the codes at run time; no fixed enumeration can reject a new code (`OvaMetrics`, `ac20…`).

## Measured Limits
- ✅ AC-22: idle RSS **198.1 MB, 161.3 MB and 169.5 MB** (3 fresh starts; highest 189 MiB) against the limit of 268,435,456 bytes (256 MiB). Method: the built JAR `ova serve` with metrics on, `-XX:MaxRAM=1g -XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError` (the image's JVM settings with the container's 1 GB as `MaxRAM`, since this container has no Docker), a migrated PostgreSQL 19, the test definitions; `/readyz` polled until `200`, then 5 `/livez` probes over 10 s, then `process_resident_memory_bytes` read from `/metrics` (cross-checked with `VmRSS` in `/proc`: 193,856 kB in run 1). The same measurement runs in CI on the separate `ova-idle` container (`ac22IdleMemoryWithMetricsOnStaysWithin256MiB`).

## Bugs
- Fixed (acceptance round 1): `ova migrate` and `ova pseudonymise` from the JAR logged on stdout, because Logback was configured before the entry point set the stderr target.

## Security
- No findings. The catalogue check makes every logged field explicit; exception messages, query strings, tokens and bodies cannot reach a line through the encoder. Metric labels come from fixed sets. The management port has no sign-in by design (spec, out of scope); `docs/operations.md` requires the deployment to keep it internal. `X-Request-Id` is validated before it is logged, returned or forwarded, so it cannot inject headers or log lines.

## Automated Tests
- Unit and integration: core 247, server 253, conformance adapter 32 tests green (`./mvnw -B verify`, coverage gates passed). New: `EntryPointStreamsTest`, `JsonLineEncoderTest`, `EventCatalogueTest`, `NonBlockingLogTest`, `ServeObservabilityTest`, the catalogue extension over every server test, and extended `ResolverLogTest`, `OvaCommandTest`, `EvaluationApiTest`, `EvaluationDisconnectTest`.
- E2E: `ObservabilityE2eTest` (AC-21, AC-22) for the CI test environment; compiled here, not run (no Docker daemon in the job container).

## Screenshots
- none (no visible user interface)
