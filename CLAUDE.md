# Project Map

This project runs through the **Software Factory**. off-evaluator is the OFF Evaluator (OVA) of the Open Fitness Framework: a Java service and CLI that keeps each organisation's trust policies, builds evaluation requests from the OFF Catalogue and produces fitness decisions with `off-core`. It is delivered as an OCI image and a runnable JAR and is not deployed from this repo.

## Workflow
1. `/init`: once at the start (done). Briefing → vision (`docs/PRD.md`), stack (`docs/stack.md`), text guide for API and CLI (`docs/design-system.md`), operations (`docs/operations.md`), feature map (`features/INDEX.md`), skeleton.
2. `/write-spec PROJ-X`: write the spec for a feature in an interview → `features/PROJ-X-name/spec.md`. The spec is the contract.
3. `/to-factory PROJ-X`: hand over to the factory. The factory builds, tests and opens a pull request.
4. Review and merge the pull request.

## Where things are
- `docs/briefing.md`: starting point and scope
- `docs/PRD.md`: vision, goals, constraints and the decisions from `/init`
- `docs/stack.md`: technical decisions and conventions (binding for the factory)
- `docs/design-system.md`: no visual design; vocabulary, problem details and CLI conventions
- `docs/operations.md`: what this project delivers, the state, secrets, settings and health components the combined deployment needs, deviations
- `features/`: feature map and per feature `spec.md` (you), `design.md` + `qa-report.md` (factory)
- `.factory/setup.json`: how to install and check; `.factory/Dockerfile`: adds the JDK to the factory job image
- Specification: https://github.com/open-fitness-framework/off-specification (tracks `0.3-draft`); shared library: https://github.com/open-fitness-framework/off-core

## Rules
- Spec first, then implementation. No feature without `spec.md`.
- `./mvnw -B spotless:check` and `./mvnw -B verify` must be green (enforcer, Error Prone + NullAway, tests, coverage).
- The core (`off-evaluator-core`) knows no HTTP. Evaluation is deterministic: no clock, randomness or network inside it.
- Policies are never taken from request, report or catalogue content; the only exception is open trust, chosen explicitly by the caller.
- All fetched content is untrusted and goes through the one fetcher with the Section 13 controls. No tokens, request bodies, policy or report content or keys in logs. No test reads `docs/` or `features/`.
- Spec ambiguities become issues on the specification repo.
- Commits: `type(PROJ-X): description`, in English.
