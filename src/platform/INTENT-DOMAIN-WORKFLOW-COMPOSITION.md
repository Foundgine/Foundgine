# Intent decomposition and cross-domain workflow composition

## Responsibility boundary

The caller submits the original natural-language intent. It does not choose domains, model names, contract versions, service identifiers or workflow steps.

The workflow orchestration boundary obtains versioned `IntentDomainMetadata` snapshots from trusted domain API configuration. An intent requirement interpreter proposes a decomposition. Its output is untrusted, even when an LLM produced it. Foundgine validates source spans, identifiers, dependencies and graph acyclicity before grounding.

The workflow-level lexical grounder ranks each requirement against all discovered domain metadata. A matched business `Service` is resolved to its published semantic `Subworkflow` through the Service-to-Subworkflow declaration (`subworkflow.services` or the workflow implementation reference). A Service without exactly one published Subworkflow is rejected; it is never dispatched as a direct endpoint/handler by this composer. A directly matched Subworkflow may also be selected. Model and relationship candidates are grounding evidence; they are not dispatch targets. Candidate scores and alias weights are lexical evidence, never authorization decisions.

## Requirement proposal contract

A requirement contains:

- a stable local identifier;
- the exact text extracted from the original intent;
- a half-open source span into the original intent;
- explicit dependency identifiers.

The validator rejects invented or altered text, overlapping spans, duplicate identifiers, unknown dependencies, self-dependencies and cycles. The planner does not invent dependency edges. The interpreter must declare a dependency when the wording establishes an execution prerequisite; otherwise requirements remain independent.

`IIntentRequirementInterpreter` / `IntentComposition.Interpreter` is a provider boundary. An AI implementation belongs in a Temporal Activity (or another host-controlled, non-replay boundary), not directly in replay-sensitive workflow code. Provider output must pass the same validator.

## Composition result

A successful plan contains:

- a SHA-256 fingerprint of the original intent;
- sorted domain metadata version/fingerprint references;
- one selected semantic subworkflow per requirement, with the originating business Service recorded when Service matching selected it;
- selected capability and required-claim declarations;
- service input/output Evidence references when available;
- explicit dependency edges;
- the selected domain metadata fingerprint on every step.

A plan is rejected for unmatched or ambiguous executable candidates. A high lexical score does not authorize execution. Dispatch must independently validate tenant/host context, capability authorization, metadata fingerprint, contract version, Evidence shape, mutation policy and concurrency constraints.

## Temporal determinism

Interpretation, metadata retrieval and plan compilation must happen in Activities. Their complete outputs are recorded in Temporal history. Replay consumes the recorded proposal, snapshots and compiled plan; it must not call an LLM, fetch live metadata or re-ground against a newer vocabulary. Replanning is an explicit new plan/version decision, not an implicit replay side effect.

## Current implementation boundary

The provider-neutral requirement proposal validator and deterministic service/subworkflow plan compiler are implemented in C# and Java. They compile a multi-domain plan from supplied metadata snapshots and explicit dependencies. The AI interpreter provider, live metadata discovery activity wiring, generic Temporal subworkflow dispatcher and domain-side service execution adapters remain integration work. This increment does not claim dynamic Temporal execution is complete.

## Why the interpreter is a provider boundary

A lexical matcher can rank known metadata, but it cannot reliably decompose an arbitrary business request into all of its required outcomes. The interpreter may use an LLM or another semantic provider, but its response is a proposal rather than an execution plan. Source-span validation ensures each requirement is grounded in the submitted text; the metadata grounder then restricts execution candidates to capabilities actually published by domains. The interpreter cannot supply trusted tenant identity, authorization, contract versions or executable implementation details.
