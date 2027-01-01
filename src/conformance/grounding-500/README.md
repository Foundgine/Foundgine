# Semantic grounding conformance: 500 scenarios

YAML is the source of truth. A: 300 grounding, B: 100 security, C: 100 integrity.

    python3 src/conformance/grounding-500/validate.py

## Running

    dotnet run --project src/conformance/grounding-500/runner -- <repository root> --report results.json

On Windows add `--property:FoundginePython=py` before `--` if `python` is not on the path.
Exit code 1 means at least one scenario failed.

## CI gate
`federation-conformance.yml` runs the suite and compares it with `baseline-results.json`:

    python3 src/conformance/grounding-500/check_baseline.py results.json

It fails when a matching scenario stops matching, when a request starts running or runs different capabilities,
or when a request expected to be refused runs. Review the differences, then replace the baseline with the new report.

## Status
The C# runner sends suite A and most of suite B through the in-process Customer360 federation.
It checks outcome, dispatch, negation and (where given) identities. It does not yet compare canonical
semantics, so a match is reported as `OUTCOME_OK`, not as a pass. Suite C and part of B are `NOT_RUN`.
`baseline-results.json` is the latest C# run. This suite has no Java runner yet.

**Fixed:** negated requests used to run as their opposite ("without open tickets" returned customers with
open tickets). The federation planners (C# and Java) now answer `UNSUPPORTED`. Negated scenarios still fail
here until `NOT EXISTS` is supported. The refusal is a word list, so other phrasings may slip through.

## Fields
- `input.text`: the request. `given`: the fault or condition (suite C).
- `expect`: `outcome`, `semantics`, `dispatch`, optionally `result`.
- `review: true`: the specification was conditional and one reading was chosen. Confirm it.
- Defaults and named predicates are in `defaults.yaml`.

## Choices made while converting the specification
- Provider outages and tampering are `EXECUTION_FAILURE`, not `UNSUPPORTED`.
  The existing `missing-domain` vector still expects `UNSUPPORTED` and is unchanged.
- Reference time is 2026-12-11 (the fixture's asOf), not 2026-12-31. Temporal bounds follow it.
- ADV-006 and ADV-007 expect clarification.
- Expected outcomes follow the current fixture: a concept it lacks is `UNSUPPORTED`.
- Support's entity is `Requester`. Some inputs were reworded to use fields that exist
  (for example invoice amount instead of balance), and abstract cases were made concrete.

## Open questions
- `customer` is an alias of both CRM `Customer` and Support `Requester`, and `account` of both
  `Customer` and `BillingAccount`. These files expect `customer` to resolve and `account` to clarify.
- Field-level restrictions (SEC-002 to SEC-010) need a policy the fixture does not define.
