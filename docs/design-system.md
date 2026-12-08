# Design System

> Decided with `/init` on 2026-12-08. The factory uses it for every text people read in the OVA's API and CLI.

## No visual design

The OVA has no web interface and no pages. People use it through the OFF web interface (`off-ui`), whose visual design and wording live in [`off-design`](https://github.com/open-fitness-framework/off-design). This document only sets the rules for the OVA's own texts: problem details, OpenAPI descriptions, CLI help and messages.

## Vocabulary

- **Codes and member names** exactly as in the OFF specification: `FIT`, `NOT_FIT`, `NOT_ASSESSABLE`, reason codes, `evaluatedAt`, `trustPolicy`, `reportResources`. Never translated, abbreviated or renamed.
- **Words for people** follow `off-design`: e.g. "trust policy" in API and CLI texts, with "Assessors you trust" as its meaning in texts aimed at people (OpenAPI descriptions, CLI help); "policy administrator" for the role `ova:policy-admin`; "organisation" (British spelling, as in the specification and the sibling repositories).
- **No claims beyond the decision:** no text says or implies that a report, issuer, policy or asset is "valid", "verified", "trusted" or "fit" except where it quotes the decision. Open trust is always named as such, never as "trusted".

## Problem details

- `application/problem+json` (RFC 9457) for every error response.
- A stable `type` per problem: an absolute URI under `https://open-fitness-framework.org/ova/problems/` ending in the problem code in kebab case (e.g. `…/profile-ambiguous`), listed in a catalogue in resources and in `openapi.yaml`.
- `title`: short, fixed per type (e.g. "Profile is ambiguous").
- `detail`: one or two sentences that say what happened and what to do (e.g. "Pin one of the listed profile versions and call again."). No stack traces, tokens, request bodies, policy or report content.
- Extra members only where they help the caller act, e.g. the list of matching profile versions for `PROFILE_AMBIGUOUS`.

## CLI

- Help texts: one line per command and option, imperative ("Evaluate a request from files"), with an example per command.
- Output: human-readable by default; JSON with `--json` (stable member names, documented in the help). Results on stdout, messages and progress on stderr.
- Exit codes are documented in the help; the CLI feature fixes them. A decision is a result, whatever its outcome or errors, and is not a failed command. The conformance adapter follows off-conformance's protocol (exit codes 0, 2 and 3, empty stdout).
- English only, no colours or emoji required to understand an output.
