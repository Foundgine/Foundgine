# Enterprise definition architecture

## Authoring layout

`crm/definition/` and `erp/definition/` are the canonical domain authoring roots. Each contains:

- `domain.yaml`: domain identity and version
- `entities.yaml`: entity and property declarations
- `relationships.yaml`: relationship targets, cardinality and join properties
- `aliases.yaml`: semantic aliases and weights
- `persistence.yaml`: provider-neutral database source mappings
- `authorization.yaml`: semantic actor and read-boundary contract
- `workflows.yaml` + `workflows/*.yaml`: Temporal workflow plans (root file with an `include:` list, one file per workflow; see `docs/workflow-execution-contract.md`)
- `integrations.yaml`: cross-domain integration contract catalogue

Run `python3 scripts/compile-enterprise-yaml.py` to compile the compatibility resources consumed by the current CRM and ERP hosts, and `python3 scripts/workflow-codegen/generate.py` to validate the workflow plans and write `generated/workflow-ir.v1.json`. Run both with `--check` in CI to detect drift. Generated files must never be edited directly.

## Generated artifacts

| Artifact | Consumer |
|---|---|
| `crm/src/Crm.Api/Configuration/crm.yaml` + `crm/`, `erp/src/main/resources/foundgine/erp.yaml` + `erp/` | CRM and ERP Foundgine configuration loaders (semantic entities only): a root file with an include list, plus one file per database (`assets/`), model (`models/`) and integration (`integrations/`), the same layout as the Advanced Supply Chain sample |
| `generated/workflow-ir.v1.json` | Java plan interpreter and `PlanConformanceTest`; 7 native plans (BotNegotiation, CustomerFulfilment, CustomerOnboarding, CustomerToCash, QuoteToOrder, ReturnProcessing, ReturnResolution) |

Only artifacts with a runtime or test consumer are generated. Entity, authorization, persistence and integration catalogues and per-entity C#/Java definition records were removed because nothing consumed them; the YAML files are the single representation of that data. Reintroduce an output together with the code that reads it.

## Migration boundary

This is the first structural migration, not a claim that every application statement is already generated. Current C#/Java domain models, persistence implementations, activity handlers, and complex Temporal state machines still contain executable behavior. The YAML catalogues now establish canonical ownership for domain metadata and workflow/integration contracts; the next migration must replace those duplicated declarations with generated artifacts while preserving handwritten provider adapters and side-effect handlers. In particular, `definition/workflows.yaml` catalogues existing workflows but does not yet generate their complete deterministic Temporal implementations.

## Required invariants

1. Domain facts are authored once in the owning domain's YAML.
2. Generated compatibility artifacts are deterministic and drift-checked.
3. CRM and ERP remain separate bounded contexts and persistence owners.
4. Cross-domain references are explicit; no shared database model is introduced.
5. Authorization defaults to deny and tenant scoping remains enforced by the host.
6. Workflow orchestration definitions must be deterministic; I/O and provider side effects execute through activities/adapters.

## Entity inventory semantics

`entities.yaml` is the complete persistence-model inventory for each domain. Each entity may declare `semantic: false` when it is an EF-only/JPA-only projection, composite-key persistence type or infrastructure record rather than a Foundgine semantic entity. Such entities are validated and kept in `entities.yaml` as the persistence inventory, but are deliberately omitted from the legacy semantic compatibility YAML until the runtime model supports their intended role. This distinction prevents a persistence inventory expansion from silently changing the existing semantic query surface.

Authorization YAML now owns the CRM orchestrator read grants and ERP role read grants, tenant row predicates and internal-field exclusions. The compiler rejects unknown entity grants, missing row predicates and exclusions that do not exist on the declared entity.

## Remaining migration work

- Generate EF Core/JPA mapping configuration (key shape, column metadata, indexes, constraints, relationships). `persistence.yaml` currently records connection, schema and table ownership only.
- Generate Foundgine model registrations and replace `CrmModel` / `ErpFoundgineModel` only after the generated model has equivalent semantics and tests.
- No workflow is deferred any more. CustomerToCash is native: its keyed signal state and completion gate are the `cash.*` hooks bound by `CustomerToCashHooks`. BotNegotiation and CustomerFulfilment are native too: their `negotiation.*` and `stitch.*` hooks are bound to `NegotiationRules` and `StitchSession` by `NegotiationHooks` and `StitchHooks`; CustomerFulfilment's wave of parallel reads is the `fanOut` node.
- Generate Temporal workflow interfaces and implementations (Java, C#) over the interpreter, with a `TemporalPlanRuntime` adapter.
- Generate API/service adapters where behavior can be expressed declaratively. Provider calls, transaction boundaries and side effects stay explicit extension handlers.
- Add parity tests comparing generated behavior with the handwritten implementations.

## Safety rule

Do not delete handwritten runtime code until generated output has equivalent behavior and parity tests cover the public API, persistence schema, authorization matrix, workflow signals/queries, retry/compensation behavior and end-to-end scenarios.
