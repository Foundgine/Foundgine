# Customer360 agent comparison

This benchmark compares three execution strategies under one model, caller, tenant, scenario set and authorization contract:

1. `foundgine`: one model-facing federation capability; Foundgine resolves domain semantics, authorizes and executes.
2. `maf-agent`: one Microsoft Agent Framework agent with CRM, Finance, Commerce and Support tools; each tool adapter enforces the same caller/tenant/domain policy.
3. `maf-workflow`: sequential specialist agents and a synthesizer; each specialist uses the same enforcing adapters and caller context.

## Lexical grounding experiment

`lexical-grounding.yaml` is the configurable vocabulary source. It defines aliases at domain, entity, attribute, relationship, value and intent levels, plus explicitly ambiguous phrases. Alias matches are candidate evidence only: they do not grant permission or establish a relationship. The semantic catalog remains authoritative for relationship composition and field existence.

`permutations.yaml` defines deterministic template/slot permutations, expected canonical signatures and strict generation caps. The C# generator computes a bounded Cartesian product in YAML declaration order. It does not shuffle, use unbounded factorial expansion, or silently exceed the configured limits. Ambiguous, conflicting and unknown-term groups deliberately expect clarification rather than a guessed canonical operation.

The required reasoning sequence is: business outcome → lexical candidates → canonical concepts → declared relationship path → ambiguity/conflict check → grounded intent. Foundgine then performs authorization, relationship validation, planning, execution and evidence production. Agent grounding quality and platform authorization correctness must be scored separately.

Commands:

```powershell
# Validate the YAML catalog and count generated cases without calling a model or services.
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --validate-lexicon

# Generate the bounded deterministic permutation corpus.
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --generate-permutations
```

`CUSTOMER360_PERMUTATIONS_OUTPUT` optionally overrides the JSON output path.

## Shared authorization policy and arm boundary

`Authorization/authorization-policy.yaml` is the single policy source for all arms. It is default-deny, takes subject, tenant and roles only from the host, and separates read access for the expanded CRM, Finance, Commerce and Support domains. `AuthorizationParityGate` is the common preflight each arm's domain-tool adapter must call before any domain request. A model-provided identity, tenant, role or alias can never satisfy this gate. Explicit deny wins over allow. `BenchmarkArmRegistry` refuses execution unless all three required arm IDs (`foundgine`, `maf-agent`, `maf-workflow`) are registered.

The shared gate and policy are a parity foundation, not proof that the three arms are already wired. Each concrete adapter still needs to call the gate on every operation and then invoke its real platform authorization mechanism. Parity tests must compare allow/deny decisions for the same caller, tenant, domain and operation across adapters.

Validate the shared authorization policy against a small allow/deny matrix without calling model or domain services:

```powershell
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --validate-authorization
```

Lexical analysis can be inspected without model calls:

```powershell
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --analyze-prompt "Find paid and unpaid payments for Acme"
```

This reports candidate matches, configured ambiguous phrases and mutually-exclusive value conflicts. It does not infer authorization, validate actual entity relationships, or execute a query.

## Measurement gate and current limitations

The default invocation intentionally refuses to produce benchmark results. The local OpenAI-compatible client requires provider-reported prompt and completion token usage; no estimate is permitted. The Foundgine federation arm has been implemented but is not yet compile- or runtime-verified. The two MAF execution arms, independent authorization parity evidence, MAF sequential-workflow compile verification, result/evidence scorer, rotating runner, warm-up/idle energy marks, `marks.jsonl` integration and real-service E2E are not yet implemented. Endpoint configuration alone does not satisfy this gate.

Do not report latency, token efficiency, energy efficiency or comparative correctness until all arms execute the same cases and pass authorization-parity checks. The benchmark must fail closed on missing token usage, missing domain evidence, incomplete arms or partial runs.


## Scenario corpus and authorization parity evidence

`Arms/ScenarioCatalog.cs` validates and materializes the canonical `scenarios.yaml` set. The same immutable `Scenario` instances are intended to be passed to each arm; adapters must not rewrite prompts, expected outcomes or required-domain lists. The loader rejects duplicate IDs, unsupported statuses, empty prompts and scenarios without a required domain.

`Arms/AuthorizationParityMatrix.cs` defines a shared nine-probe matrix covering allowed CRM/Finance/Commerce/Support reads and denied wrong-domain, cross-tenant, write, unknown-role and missing-subject access. `EvaluatePolicy` is a policy-level sanity check only. It is deliberately not described as evidence that a concrete adapter or platform enforced the policy. A measured run must collect results independently from all three arms and call `DemandComplete` before scoring.

Additional offline checks:

```powershell
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --validate-scenarios
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --validate-authorization-parity
```

The two MAF execution adapters and independent parity evidence for all three arms remain separate implementation requirements. The Foundgine arm must also be compile- and runtime-verified. Do not interpret successful YAML or policy validation as proof of execution-arm parity.


## Federation alignment

Checkpoint 23 expands the canonical Customer360 federation rather than maintaining an ERP-shaped benchmark-only model. CRM remains the customer identity owner; Finance owns invoices and payments; Commerce owns orders, shipments and returns; Support owns requesters and tickets. The benchmark lexical catalog and scenarios use those same domain names and capabilities.

The Commerce domain is a distinct bounded context, not a renamed ERP domain. Its host-issued `commerce.read` claim is required for order, shipment and return reads. Finance reads continue to require `finance.read`; CRM and Support retain their existing claims. The three comparison arms must still execute the same canonical scenarios and independently enforce the shared host-resolved policy.

The federation model expansion and generated artifacts do not constitute evidence that all three benchmark execution arms are implemented or measured. The Foundgine adapter exists in source but remains unverified; both MAF adapters remain outstanding. Keep the measurement gate closed until all three arms execute live domain calls, return required evidence and independently pass authorization parity.


## Foundgine federation execution arm (Checkpoint 24)

The `foundgine` arm now loads `codegen/input/Customer360/definitions` through `FederationDefinitions.Load`, creates HTTP endpoints from the canonical enterprise manifest, and invokes the existing `Orchestrator` through the `customer-360` entry. It does not define a benchmark-only federation or call domain APIs directly. The arm performs the common policy preflight using the authenticated host context; the orchestrator receives those host-resolved claims for its planning pre-check. The original bearer token is forwarded unchanged, and each domain HTTP boundary independently authenticates and authorizes it again.

Run the Foundgine arm against the local generated services after starting the Customer360 stack:

```powershell
$env:CUSTOMER360_CALLER_TOKEN = 'dev-analyst-token' # local development only
$env:CUSTOMER360_SUBJECT_ID = 'local-analyst'       # injected by the trusted benchmark host
$env:CUSTOMER360_TENANT_ID = 'dev-tenant'
$env:CUSTOMER360_CALLER_ROLES = 'crm.read finance.read commerce.read support.read'
dotnet run --project src/csharp/benchmarks/Customer360.Agent/Customer360.Agent.csproj -- --run-foundgine
```

For production-like runs, the host must inject a real bearer token and its independently authenticated subject, tenant and roles. Never populate these values from a scenario, prompt or model response. `CUSTOMER360_AS_OF` can pin the temporal snapshot for repeatable comparisons. The arm currently reports zero model tokens because it does not call a language model; the other arms must report provider-supplied usage, never estimates.

This is an implementation increment, not completion of the benchmark. The MAF single-agent and sequential-workflow adapters, independent parity evidence, end-to-end execution and the measurement gate remain blocked until implemented and verified. The environment used to prepare this checkpoint has no .NET SDK, so compilation and live endpoint execution have not been verified.


## Cost accounting (checkpoint 25)

See `CHECKPOINT-25-STATUS.md` and `Costing/`. Run `--validate-cost` for the arithmetic self-test and `--cost-report <results.json>` once arms emit provider-reported usage and `Costing/cost-config.yaml` holds sourced prices and infrastructure rates. Estimated figures are never published as actual cost.

## Gemini 3 via the OpenAI-compatible endpoint

Gemini 3 models return a thought signature on every tool call (`extra_content.google.thought_signature`) and answer the
next turn with `400 ... missing a thought_signature` if it is not echoed back. `Infrastructure/GeminiThoughtSignaturePolicy.cs`
is registered on the OpenAI client used by both MAF arms and round-trips the field by tool-call id. It never fabricates a
signature, only supports non-streaming calls, and is a no-op for endpoints that do not return the field.


## Pros and cons of each approach

General design trade-offs. The benchmark does not measure hallucination, drift, development effort or maintenance.

### Foundgine

Pros:

- No model call to answer, so no per-question AI charge or model drift.
- The same question on the same data and definitions takes the same path.
- Permissions are checked by code, again at each service.
- New combinations of described conditions need no new code.

Cons:

- Someone has to write and maintain the business words, rules and services in YAML.
- Understands only the phrases you describe. Other wording is refused or sent back for clarification.
- Does not answer “or” questions in this test.
- A new dependency to learn and run. Requests that go around it are not checked.

### Hand-written web API

Pros:

- Predictable, easy to test and uses familiar tools.
- Full control over each query and response.
- No model call.

Cons:

- Each supported question or filter combination has to be designed and built by a developer.
- New sources, fields and rules mean code changes, tests, releases and ongoing maintenance.
- Cannot take a free-text question it has no plan for.
- Permission and business rules can drift between endpoints unless they are shared.

### One AI agent

Pros:

- Accepts free and unexpected wording.
- Can combine tools, including “or” logic, without new endpoints.
- Quick to try.

Cons:

- Can hallucinate, pick the wrong tool, drop a condition or join results wrongly.
- Answers can vary between runs, and behaviour can drift when the model or prompt changes.
- Costs tokens on every question and waits on a model.
- Open to prompt injection, so permissions must be enforced outside the model.
- Tools still have to be built and maintained.

### Team of AI agents

Pros:

- Each specialist sees only its own tools.
- Domain instructions can be owned and changed separately.

Cons:

- Carries the single agent’s risks.
- More model calls, so usually more cost and delay.
- An error or omission in one hand-off can carry into the answer.
- Harder to trace and debug.

## C# and Java

The run scripts also run the two arms that call no model in Java (`java/ReadBench.java`, JDK 21 and Maven) as `foundgine-java` and
`web-api-deterministic-java`, against the same C# domain hosts, so only the calling side differs. The report adds median
elapsed time per scenario, the wall-clock time of each run and any scenario where C# and Java disagree. The MAF arms are
.NET only. The arms that call no model run one untimed pass over the scenarios before the timed one (`-Warmup N` or
`--warmup N`; 0 turns it off), and the report shows each process's first call separately. The MAF arms are not warmed up,
because that would spend model tokens, so their times are not comparable with warmed-up ones. Skip with `-SkipJava` or `--skip-java`.
