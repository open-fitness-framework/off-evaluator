# Design: PROJ-7 Evaluation of Supplied Requests

**Spec:** [spec.md](spec.md)

## A) Components
```
off-evaluator-core (no HTTP)
+-- definition                     new
|   +-- Definition folder          reads OVA_DEFINITIONS_DIR once: *.json directly in the folder
|   |                              (not starting with "."), at most 16 MiB each; id from the document,
|   |                              digest = SHA-256 of the file; built into off-core's SupportedDefinitions
|   +-- Attribute completeness     the built-in §7.3 plug-in, used only for the Appendix A definition at
|   |   plug-in                    its exact digest; every other definition is "generic only"
|   +-- Supported set              off-core's set plus, per definition, "plugin" or "generic-only"
+-- evaluate                       new
|   +-- Byte budget                per instance, OVA_EVALUATION_MEMORY_BYTES; one lease per evaluation;
|   |                              waits in order of arrival, at most 10 s; then "capacity"
|   +-- Evaluation service         one call = one evaluation: evaluatedAt / decidedAt rules, the pinned
|   |                              request ref, authorized policies from the store, PROJ-6 resolution,
|   |                              off-core's Evaluator, the evaluation record
|   +-- Evaluation record          reports (accepted, excluded, duplicate, irrelevant, not-checked),
|                                  trust policy state, definitions used, PROJ-6's resolution record
+-- resolve / fetch                PROJ-6, extended: every byte a fetch receives, every cache hit and
                                   every store policy is taken from the evaluation's lease; the total
                                   per evaluation is OVA_EVALUATION_MAX_TOTAL_BYTES, checked before a
                                   byte is taken from the lease (total guard)

off-evaluator-server
+-- config/Evaluation configuration  OVA_DEFINITIONS_DIR, OVA_EVALUATOR_ID,
|                                    OVA_EVALUATION_MAX_BODY_BYTES, OVA_EVALUATION_MEMORY_BYTES,
|                                    OVA_EVALUATION_MAX_TOTAL_BYTES
+-- http/Evaluation API              GET /v1/definitions/supported (public)
|                                    POST /v1/evaluations (sign-in, role ova:evaluate)
|   +-- Request body                 application/json (raw bytes) or multipart/form-data
|   |                                (one "request" part, "file" parts), read against the body limit
|   |                                and the byte budget as the bytes arrive
|   +-- Evaluation JSON              {decision, request, record}
+-- cli/serve                        builds definitions, budget and service at start; logs the count
```

## B) Data Model
Nothing is stored. In memory only:

- **Supported definitions:** per file the reference (`id`, SHA-256) and the parsed document; read once at start, never reloaded.
- **Byte budget:** bytes in use by all running evaluations, never above `OVA_EVALUATION_MEMORY_BYTES` (default 80 MiB: the total of 64 MiB plus a 16 MiB request). Counted: the request body as it is read, the bytes each fetch has received so far, resolved artifacts (cache hits and store policies included) until the answer is sent. Supplied files that no pinned artifact uses are given back after resolution.
- **Evaluation answer** (not kept after the response):
  - `decision`: off-core's `FitnessDecision` (or the OVA's `RESOURCE_LIMIT` error decision when PROJ-6 hits a limit);
  - `request`: the received request as JSON, or `null`;
  - `record`: `reports` (one per `reportResources` entry: `id`, `digest`, `status`, `reasons` or `duplicateOf`), `trustPolicy` (`id`, `digest`, `state`: `authorized`, `retired`, `not-in-store`), `definitions` (`id`, `digest`, `support`), `resolution` (PROJ-6's record as JSON).

## C) Technical Decisions
- **Decision and inventory from off-core, in two passes:** `Evaluator.evaluate` gives the decision exactly as off-core writes it. For a completed decision, `EvaluationPreparation.prepare` runs again on the same verified bytes to get the per-report inventory (excluded, quarantined, duplicate, applicable). Both passes are deterministic, so they agree. An error decision skips the second pass (every report is `not-checked`).
- **Report status from inventory plus trace:** excluded and quarantined entries are `excluded` with off-core's reasons; duplicates name their primary; an applicable report is `accepted` if an `acceptedTrace` entry names its payload `id`, `excluded` (distinct, sorted codes) if only `excludedTrace` entries name it, otherwise `irrelevant`.
- **Authorized policies:** the organisation's versions that are not retired (`PolicyStore.authorizedSet`, read anew per call). off-core requires at least one authorized policy, so an organisation without versions gets a placeholder reference (`urn:ova:no-authorized-policy`) that no store holds; off-core then writes `POLICY_UNAVAILABLE` as for any unauthorized policy (EC-1).
- **Request that is not valid (AC-17):** step 1 is checked before anything else (size, `EvaluationRequest.read`, `requiredExtensions`, more than 10,000 `reportResources`); then nothing is resolved, the store is not asked, and off-core decides on the request bytes alone.
- **Budget hooks into PROJ-6:** the resolver and fetcher take an allowance per evaluation. The fetcher takes bytes in 64 KiB steps as they arrive (the whole `Content-Length` before allocating it); a fetch that does not resolve gives its bytes back. A cache hit and a store policy are taken when resolved.
- **One total for resolver and off-core (AC-47):** `OVA_EVALUATION_MAX_TOTAL_BYTES` (default 64 MiB, 16 MiB to 256 MiB) is passed to the resolver in place of its fixed 256 MiB and to off-core as `EvaluationLimits.withMaxTotalResolvedBytes`. off-core 0.2.0 holds each verified report as a model plus a JSON copy, several times its bytes, so 256 MiB does not fit in the 600 MB heap of a 1 GB container.
- **Over the total never waits (AC-47):** the resolver wraps the evaluation's lease in a total guard that counts what the resolution holds (bytes received by its fetches, cache hits, store policies, matched supplied files). A take that would pass the total plus 1 MiB (16 fetches × the 64 KiB a fetch reserves ahead) ends the resolution with `RESOURCE_LIMIT` before it asks the budget, so an evaluation over the total never waits for room. The exact check stays as in PROJ-6: the sum of resolved artifacts over the total ends the resolution as well.
- **Waiting and deadlock:** a wait for the budget is served in order of arrival of the evaluations and lasts at most 10 s; then `503 EVALUATION_CAPACITY` with `Retry-After: 5`. When every evaluation that holds bytes is itself waiting, none can ever proceed; then the youngest of them ends at once with `503 EVALUATION_CAPACITY` and gives its bytes back, so the oldest can finish.
- **Caller gone (EC-6):** after the body is read, the evaluation runs on a thread of its own while the handler checks the caller's connection every 100 ms with a non-blocking read (Jetty reports no close while the handler is not reading). End of input or a reset interrupts the evaluation: its fetches are cancelled, a wait for the budget ends, and its bytes go back as soon as its thread has ended; one info line `evaluation cancelled reason=caller-closed`, no error. Bytes after the body (a pipelined request) stop the check and the answer closes the connection. HTTP/1.1 only, the only protocol the OVA serves.
- **Body reading:** our own small multipart reader on the exact bytes (no temporary files, nothing decoded or normalised); the body limit and the budget apply as the bytes arrive, with or without `Content-Length`.
- **The answer is written as bytes:** the decision's JCS bytes, the request's original bytes when they are strict JSON (else `null`), and the record written with Jackson.
- **Lenient read of `evaluatedAt` and `id`:** the request bytes are parsed as strict JSON (at most 16 MiB) only to find `evaluatedAt` (§4.2) and an absolute-URI `id`, also when the request is otherwise invalid (AC-23, AC-27).
- **Clock and ids injected:** `Clock` and `Supplier<UUID>` come from `ova serve`; tests use `Clock.fixed`.

## D) Dependencies
None new.

## E) Backend Needed?
Yes: two endpoints, five settings checked at `ova serve` start.

## F) Operations
- **New dependencies → health check:** none.
- **New state → `state`:** none (nothing stored); the definitions folder is configuration, mounted read-only.
- **New secrets:** none.
- **Settings:** `OVA_DEFINITIONS_DIR`, `OVA_EVALUATOR_ID`, `OVA_EVALUATION_MAX_BODY_BYTES`, `OVA_EVALUATION_MEMORY_BYTES`, `OVA_EVALUATION_MAX_TOTAL_BYTES` in `docs/operations.md`, section 6, with the note on one folder for all instances.
- **Feature flag:** none.

## Decision Log
- **Decision:** two off-core passes (decision, then inventory) | **Alternative:** rebuild the decision from the inventory | **Trade-off:** the decision is exactly off-core's; a completed evaluation verifies reports twice (2026-12-09)
- **Decision:** youngest deadlocked evaluation ends at once | **Alternative:** let all wait the full 10 s | **Trade-off:** under overload at least the oldest evaluation finishes instead of all ending with 503 (2026-12-09)
- **Decision:** placeholder authorized policy for an organisation without versions | **Alternative:** OVA-written `POLICY_UNAVAILABLE` decision | **Trade-off:** the decision stays off-core's, with every other input error it finds (2026-12-09)
- **Decision:** watch the caller's connection with a non-blocking read while the evaluation runs on its own thread | **Alternative:** Jetty's failure listener, or an async handler | **Trade-off:** Jetty 12 calls no listener while the handler is not reading; the check costs one non-blocking read per 100 ms and closes the connection after the answer if a pipelined request was consumed (2026-12-09, acceptance finding F-1)
- **Decision:** own multipart reader | **Alternative:** Jetty's multipart support | **Trade-off:** exact bytes, limits and budget as bytes arrive; a few hundred lines of our own (2026-12-09)
- **Decision:** total per evaluation 64 MiB by default, guarded before the budget is asked | **Alternative:** off-core's 256 MiB with a larger container | **Trade-off:** fits the 1 GB container with trusted reports (measured: about 500 MB live heap for one 60 MiB evaluation); larger evaluations get `RESOURCE_LIMIT` until off-core gets lighter (2026-12-09, answer on #24, spec amended in #26)
