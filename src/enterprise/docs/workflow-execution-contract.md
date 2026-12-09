# Workflow execution contract v1

The shared specification of the executable workflow plans in `crm/definition/workflows/*.yaml` and
`erp/definition/workflows/*.yaml`. `scripts/workflow-codegen/generate.py` validates plans against it and normalizes the
`generation: { mode: native }` plans to `generated/workflow-ir.v1.json`; the Java interpreter
(`com.enterprise.orchestration.plan`) and, in a later checkpoint, the C# interpreter execute that IR. Both runtimes must
pass the same vectors in `contracts/workflow-conformance/`.

## Authoring layout (same convention as `Foundgine.SupplyChain.Advanced.Yaml`)

- `<domain>/definition/workflows.yaml` is the root: `schemaVersion: 3`, `domain`, and an ordered `include:` list.
- One file per workflow in `workflows/`, each holding a `workflows:` list. Include paths are relative, may not leave the
  folder, each file is included once, and include order is part of the source fingerprint.
- `generation.mode`: `native` (complete plan; code is generated from it) or `deferred` (documentation only; the handwritten
  workflow is the single implementation and the plan states why).
- Handwritten implementations stay registered until the parity gate (scripts/workflow-codegen/README.md) passes.

## Plan document (native)

| Key | Meaning |
|---|---|
| `name`, `domain`, `taskQueue` | Workflow type name (what starters use), owning domain, orchestration queue. |
| `input`, `result` | `Contracts.<Record>`, a record that exists in `Contracts.java`, or a nested record of a workflow interface or of `foundgine-workflow` (`CustomerFulfilmentWorkflow.Input`, `StitchSession.StitchedResult`). Checked by the generator. |
| `status` | `initial` and the closed list `values`. Setting any other status is an error (statically and at run time). |
| `state` | Declared mutable variables with literal defaults. Only `set`, loops and signal handlers write them. |
| `retryPolicies` | Named policies. `maximumAttempts` is required; `0` means unlimited. Durations: `250ms`, `30s`, `5m`, `2h`, `30d`. |
| `procedures` | Reusable step lists with `params`; invoked inline with `kind: invoke`. `args` is in scope inside them. |
| `signals` | `name: { input, handler }`. `input` is a `Contracts.<Record>` or a C# contract record (the CRM workflows are C#). Handlers may only use `if`, `set`, `call`; `signal` is in scope. A handler sees only the results it stores itself, never the plan's steps, and the step names it stores must differ from the plan's (a handler runs between plan steps). |
| `queries` | `name: { type, source }`; `source` is an expression over `state` and `workflow` (e.g. `workflow.status`). |
| `hooks` | Names of workflow-side pure functions callable with `kind: call`. |
| `steps` | The plan. It must end in `return` (or `fail`) on every path; running off the end is a plan error. |

## Nodes

Every node has `kind`, and optionally `id` (unique), `status` (set before the node runs) and `when` (expression; the node,
including its status change, is skipped when false).

| kind | Keys | Behaviour |
|---|---|---|
| `activity` | `activity`, `taskQueue`, `timeout` (start-to-close), `input`, `retry`, `into`, `detached`, `bestEffort` | Runs to completion. `detached`: completes even if the workflow is cancelled. `bestEffort`: an activity failure is swallowed (no `into`). |
| `childWorkflow` | `workflow`, `taskQueue`, `workflowId`, `input`, `parentClosePolicy`, `idReusePolicy`, `timeout`, `into` | Starts a child and waits for its result. Failure is a catchable failure. |
| `try` | `body`, `catch` | An activity/child failure in `body` runs `catch` with `failure` = `{reason, type}`. `fail` and plan errors are not caught. A failure inside `catch` propagates. |
| `if` | `cond`, `then`, `else` | Boolean condition. |
| `wait` | `condition`, `timeout`, `onTimeout`, `into` | Suspends until `condition` (over `state`) is true or the timeout elapses; `onTimeout` runs on timeout. `timeout: none` waits without a timeout (no `onTimeout`); the runtime receives a negative timeout and only ever returns true. |
| `loop` | `counter`, `maxIterations`, `body`, `onExhausted` | `state.<counter>` counts from 1. A `return` in the body leaves the loop. |
| `parallel` | `branches` | Branches run concurrently; `return`/`fail` are not allowed inside. |
| `fanOut` | `items`, `activity`, `taskQueue`, `timeout`, `input`, `retry`, `into` | One activity per element of the list `items` (null is empty), all in flight together, for a fan-out whose size is only known at run time (a stitch wave). `taskQueue` and `input` are templates in which `item` is the element. `into` stores the answers as a list in item order. An empty list makes no call. The first failure fails the node, as for `parallel`. Not allowed inside `parallel`. |
| `set` | `state` | Assigns declared state variables. |
| `return` | `value` | Ends the workflow with the result. |
| `fail` | `type`, `message`, `nonRetryable` | Ends the workflow with an application failure. |
| `call` | `hook`, `args`, `into` | Calls a registered pure hook. |
| `invoke` | `procedure`, `args` | Runs the procedure's steps inline; a `return` inside returns from the workflow. |

## Values and templates

Values are JSON: null, booleans, exact decimals, strings, arrays, objects. In a template position (`input`, `value`, `args`,
`message`, `workflowId`, `state` assignments) a string that is **entirely** `${expression}` is evaluated; every other string
and scalar is a literal. Expression positions (`when`, `cond`, `condition`, `maxIterations`, query `source`) hold a bare
expression. Activity `into` stores the result under `steps.<name>`.

## Expressions

Roots: `input`, `steps`, `state`, `failure` (inside `catch` only), `args` (inside procedures), `signal` (inside signal
handlers), `item` (inside a `fanOut`'s `taskQueue` and `input` only), `workflow` (`workflow.status`). Grammar and precedence, lowest first: `?:`, `||`, `&&`, `== !=`, `< <= > >=`,
`+`, `!`. Literals: numbers, `'strings'` (escapes `\'` and `\\` only), `true`, `false`, `null`. Functions: `blank(x)`,
`size(x)`, `coalesce(a, b, ...)`. Lexical rules are ASCII-only: identifiers `[A-Za-z_][A-Za-z0-9_]*`, whitespace space/tab/CR/LF.

- A path through null yields null; a path through a non-object is a plan error.
- Only booleans are truthy/falsy; `null` is false in a condition; any other type is a plan error.
- `==`: null equals only null; numbers compare by value (`90.0 == 90.00`); other values compare structurally; different types are unequal.
- `<`, `<=`, `>`, `>=` need two numbers. `+` needs two numbers or two strings.
- `blank` is true for null or only ASCII whitespace; any other non-string is a plan error.
- `||`, `&&` and `?:` short-circuit.

## Failure semantics

An activity or child failure carries `type` (the engine's application failure type, e.g. `InsufficientStock`) and `reason`
(the innermost cause message, truncated to 500 characters). Retrying is the engine's job, driven by the node's retry policy
(`doNotRetry` lists failure types); a failure reaches the plan only when retries are exhausted or the type is non-retryable.
A plan error (bad plan or data) is a bug and is never caught by `try`.

## Runtime port

A runtime implements `PlanRuntime`: `executeActivity`, `executeChild`, `await(timeout, condition)` and `parallel`. The
interpreter performs no I/O, reads no clock and generates no randomness, so replay takes the same path. Signals run their
handler to completion on delivery, before the next step of the plan, which is how an early signal is remembered.

## Hooks

A hook is a deterministic workflow-side function named in the plan's `hooks:` list and called with `kind: call`: no I/O, no
clock, no randomness. Each language binds the names to its own implementation (Java: `NegotiationHooks` over `NegotiationRules`;
`StitchHooks` over `StitchSession`). A hook instance serves one workflow execution and may hold state that is a pure function of
its call sequence (the stitch session); replay makes the same calls with the same recorded answers and so rebuilds it. It is never
shared between executions. The shared vectors stub hooks:
`hooks: { name: { returns: v } }` answers every call with `v`; `hooks: { name: { sequence: [a, b] } }` answers call *n* with
item *n*, and the last item repeats.

## Limits (by design of v1)

- Written but not yet compiled or run (no Temporal SDK in the authoring sandbox): the Java adapter `plan/temporal/TemporalPlanRuntime`,
  the dynamic `PlanWorkflow` host with `PlanRegistry`, and `CustomerToCashTemporalTest` (time-skipping test server). `OrchestrationWorker` can serve chosen types from their plans: set
  `FOUNDGINE_NATIVE_PLANS=QuoteToOrderWorkflow,...` (off by default; `FOUNDGINE_WORKFLOW_IR` points at the IR file); the handwritten
  class of each named type is then left unregistered (`NativePlans`). Run
  `mvn -f temporal/workflows/pom.xml verify` first; expect to fix API-level details. Not yet generated: the C# interpreter, and
  parity tests against the handwritten workflows. Native plans are verified here only by the simulator conformance vectors.
- `CustomerToCashWorkflow` is native: the keyed signal state lives in plan state and changes only through the pure `cash.*` hooks
  (`CustomerToCashHooks`; the C# worker needs a counterpart once the C# interpreter exists). `CustomerFulfilmentWorkflow` is native: `stitch.*` hooks plus `fanOut`.
- No `switch`, no signal-with-update, no continue-as-new, no workflow versioning markers; changing a native plan after
  deployment is a workflow versioning change.
- Conformance vectors prove the interpreter's semantics; they do not prove Temporal's retry, cancellation or history behaviour.
