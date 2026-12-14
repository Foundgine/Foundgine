# Federation porting extraction matrix

Status: checkpoint 1 — source audit and extraction decisions.

Reference implementation: `src/csharp/samples/Foundgine.SupplyChain.Advanced` and its YAML v1 pipeline.
Federation source: `src/federation/{csharp,java}` and application declarations in `codegen/definitions/Customer360`.

## Governing boundary

Foundgine packages own reusable compilation, validation, metadata resolution, planning contracts, authorization enforcement and execution mechanisms. An application owns domain vocabulary, model ownership, identity anchors, cross-domain relationships, integration declarations, workflow intent/output requirements, event declarations and host adapter registrations.

Do not move Customer360 names, CRM/Finance/Support concepts, sample endpoints, credentials, fixture data, or workflow-specific output fields into a Foundgine package.

## Existing reusable implementation

| Capability | C# implementation | Java implementation | Decision |
|---|---|---|---|
| YAML root/include compilation, normalization and fingerprinting | `src/csharp/Foundgine.Runtime/Configuration/FoundgineYamlConfigurationCompiler.cs`, `FoundgineYamlIncludeResolver.cs` | `src/java/foundgine-runtime/src/main/java/com/foundgine/runtime/configuration/FoundgineYamlConfigurationCompiler.java`, `FoundgineYamlIncludeResolver.java` | Reuse as the only YAML front door. Extend schema validation/normalized document only for generic federation declarations. |
| Semantic model compilation | `FoundgineYamlSemanticModelCompiler.cs` | `FoundgineYamlSemanticModelCompiler.java` | Reuse. Domain-owned model contracts should compile into the same semantic catalog; do not create a second federation model representation. |
| Integration compilation and validation | `FoundgineYamlIntegrationCompiler.cs`, `FoundgineYamlIntegrationValidator.cs`, `FoundgineYamlIntegrationPlan.cs` | Corresponding Java classes | Reuse. Add only generic endpoint/operation/connector fields that are absent from the normalized contract. |
| Relationship stitching | `FoundgineYamlRelationshipStitcher.cs`, `FoundgineYamlStitchedExecutor.cs` | Corresponding Java classes | Reuse and extend only for declared cross-domain identity resolution. Preserve the existing invariant: stitch already-authorized/projected rows; stitching cannot widen access. |
| Host activation | `FoundgineYamlActivationPlan.cs`, `FoundgineYamlHostBindings.cs`, `FoundgineYamlAdapterContext.cs` | Corresponding Java classes | Reuse. Application host binds actual provider instances, credentials and endpoint clients. |
| Operation execution | `FoundgineYamlOperationExecutor.cs`, `FoundgineYamlOperationRequest` | `FoundgineYamlOperationExecutor.java`, request/handler/authorizer contracts | Reuse as the execution boundary; determine whether a generic domain-operation binding is missing before adding one. |
| Lexical grounding and intent composition | `src/csharp/Foundgine.Workflow/IntentDomainMetadata.cs`, `IntentComposition.cs` | `src/java/foundgine-core/...` equivalents | Reuse existing generic lexical grounder/composer. Do not port the bespoke federation scoring/planning implementation wholesale. |
| Temporal process execution | `src/csharp/Foundgine.Extensions.Temporal/Contracts/FoundgineProcessContracts.cs`, `Workflows/FoundgineProcessWorkflow.cs`, activities | `src/java/foundgine-extensions/.../temporal/contracts` and workflow/activities | Reuse existing process/activity machinery. Add a plan adapter only if the generic compiled plan cannot be represented by current process contracts. |

## Federation source file decisions

| Current source | Current responsibility observed | Target | Action |
|---|---|---|---|
| `src/federation/csharp/Foundgine.Federation/Definitions.cs` | Federation/domain/model/capability/identity/workflow DTOs; loads enterprise/domain YAML; validates cross-references; includes caller tokens and in-memory data | Runtime configuration DTOs plus compiler validation; app declarations stay in sample | Split. Move only provider-neutral declaration/compiled-plan shapes into Runtime.Configuration. Keep application parsing out of Runtime and remove caller tokens/data rows from package contracts. |
| `src/federation/java/.../Definitions.java` | Java counterpart of Definitions.cs | Same normalized YAML contract and Java Runtime DTOs | Port in lockstep with C#. |
| `Planner.cs` / `Planner.java` | Converts domain capabilities to `IntentDomainMetadata`, calls `WorkflowLexicalGrounder` and `WorkflowIntentComposer`, adds federation-specific requirement splitting and plan projection | Existing Foundgine.Workflow planner plus a generic federation-plan projection | Reuse grounder/composer. Extract only generic plan projection/validation if it is not already represented. Keep workflow-specific requirement/output rules in YAML. |
| `Orchestrator.cs` / `Orchestrator.java` | Discovers endpoint fingerprints, pre-checks claims, calls domain endpoints, intersects identity sets and composes workflow output | Runtime execution coordinator only where generic execution is missing; Temporal extension hosts durable orchestration | Split. Keep transport calls in adapters; keep authorization at each domain boundary; use generic execution bindings and plan. Do not retain a Customer360 orchestrator. |
| `DomainEndpoint.cs` / `DomainEndpoint.java` | Domain discovery/fingerprint/execute transport abstraction | Host adapter contract or existing integration operation handler | Reconcile with `FoundgineYamlOperationHandler` and temporal activity contracts. Do not add a second endpoint abstraction without proving a missing generic contract. |
| `MemoryDomain.cs` / `MemoryDomain.java` | In-memory domain implementation and fixture rows | Federation sample/test fixtures | Move/retain only under sample tests; never Runtime. |
| `Lexicon.cs` / `Lexicon.java` | Federation-specific token normalization/lexical helpers | Existing generic grounding vocabulary/normalization | Compare behavior with `WorkflowLexicalGrounder`; port only a truly generic missing algorithm, otherwise retire duplicate. Domain synonyms remain YAML. |
| `CaptureRules.cs` / `CaptureRules.java` | Validates Debezium/outbox capture declarations | YAML v1 generic compiler/schema validation; connector-specific adapter validation | Extract provider-neutral outbox/inbox declaration validation. Keep Debezium-specific constraints in its adapter/schema extension, not Customer360 runtime. |
| `PlatformRules.cs` / `PlatformRules.java` | Federation service/platform and cross-file validation | Generic configuration validation plus provider-specific validation | Split rules by scope. Generic reference integrity belongs in Runtime compiler; concrete platform topology and deployment checks stay in sample/tooling. |
| `Yaml.cs` / `Yaml.java` | Separate hand-written YAML parser | Existing YamlDotNet/Jackson-based YAML pipeline | Retire from federation implementation after parity tests prove supported YAML features and diagnostics are preserved. No second parser. |
| `Customer360RuntimeConfiguration.cs` / `.java` | Customer360-named wrapper around the existing Runtime compiler | Sample host bootstrap | Removed; both CLIs now call the generic Runtime configuration, semantic and integration compilers directly. |
| `FederationCli.cs` and `Foundgine.Federation.Cli/Program.cs` | Runs the sample federation and in-memory endpoints | Sample tooling | Keep under the enterprise sample/tooling; do not ship as a Foundgine package API. |

## Application declaration ownership

| Current application source | Declares | Target ownership |
|---|---|---|
| `codegen/definitions/Customer360/integration/enterprise.yaml` | Federation name/version, domain names, host languages, endpoint locations, links to contract/services/capture/callers/workflows | Application federation root. Preserve these as declarations; replace host-specific URLs with deployment/secret references where appropriate. |
| `.../domains/{crm,finance,support}/domain.yaml` | Domain identity, vocabulary/capabilities and domain version | Each domain owns its domain metadata. |
| `.../domains/{crm,finance,support}/model.yaml` | Domain model/property/relationship definitions | Each domain owns its model contracts. Compile into one federation catalog without transferring domain ownership. |
| `.../domains/*/data.yaml` | In-memory sample rows | Sample fixtures only; not production declarations or package inputs. |
| `.../integration/relationships.yaml` | Canonical identity, per-domain anchors, cross-domain relationships | Application federation declarations. Generic compiler validates and compiles them. |
| `.../integration/services.yaml` | Service, endpoint, operation and event metadata | Single canonical service declaration; it is included by `federation.yaml` and referenced by the federation host manifest. The redundant fragment/wrapper split was removed. |
| `.../integration/capture.yaml` | Debezium/outbox source declarations | Application-owned capture declarations; connector adapter interprets provider-specific fields. |
| `.../integration/dev-callers.yaml` | Development callers and tokens/claims | Sample-only caller fixtures. Production identity/claims must come from trusted host identity context, never YAML bearer tokens. |
| `.../workflows/customer-health.yaml` | Intent, subject identity/capability, allowed domains, derived execution mode, combine policy, limits and output projection | Application-owned workflow declaration compiled into generic plan. |
| `.../scenarios.yaml` | Demonstration scenarios | Sample tests/demo input. |
| `codegen/definitions/Customer360/federation.yaml` | Foundgine Runtime semantic-model root; includes domain models and the canonical services declaration | Keep as the Runtime compiler root. `integration/enterprise.yaml` remains a separate host manifest for domain endpoints and federation-only references; the two roots have distinct consumers and must not duplicate model or service declarations. |

## SupplyChain Advanced reference patterns

The C# sample demonstrates the intended application boundary:

- `codegen/samples/supply-chain/definitions/supply-chain/advanced.yaml` owns the root `domain`, version and ordered `include` list.
- `codegen/samples/supply-chain/definitions/supply-chain/advanced/models/*.yaml` owns model declarations and semantic relationships.
- `codegen/samples/supply-chain/definitions/supply-chain/advanced/integrations/*.yaml` owns model-to-source mappings and operations.
- `codegen/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml` owns application policy declarations.
- `Semantic/Configuration/SupplyChainYamlConfiguration.cs` is host binding code: it selects model versions, supplies CLR property types, and invokes generic Runtime compilers. It does not implement YAML parsing or domain discovery.

Federation should follow the same pattern: root + included application declarations + thin host bindings. The Customer360 domain must not be represented by a new `Customer360RuntimeConfiguration` in a package.

## Temporal boundary

Current Temporal process contracts already model named operations, compensation, approval, integration binding, tenant/initiator/business key, payload, retry policy, correlation and domain metadata fingerprints. The federation port should adapt a compiled generic plan to these contracts (or add only missing neutral fields) rather than introduce a second workflow engine.

Temporal workflow code must not contain CRM/Finance/Support model names, identity rules, output field names, endpoint URLs or business-specific step sequences. The application workflow YAML supplies those declarations; Runtime compiles and validates them; registered activity adapters perform domain operations.

## Required parity and safety invariants

1. C# and Java compile the same YAML v1 document into equivalent normalized canonical JSON and fingerprint.
2. Model/domain ownership and version references resolve deterministically; ambiguous model versions require explicit selection.
3. Every identity anchor references an existing domain, model and property with compatible types/normalization rules.
4. Every cross-domain relationship references a declared canonical identity and a valid target model/property.
5. Discovery and retrieval never grant authorization. Each domain enforces its own row/field/operation policy using trusted caller context.
6. Authorization for a multi-domain plan is checked before execution where possible, and each domain re-checks at its own boundary.
7. A metadata fingerprint mismatch or unavailable required domain fails closed; no stale plan silently executes against changed metadata.
8. Stitching combines only rows already authorized and projected by source execution; null keys do not match; one-cardinality violations fail closed.
9. Temporal receives an immutable/version-pinned execution definition and deterministic activity bindings; nondeterministic discovery/network work occurs in activities, not workflow code.
10. Outbox/inbox and capture declarations do not imply infrastructure exists. Provider adapters and deployment provisioning remain explicit.
11. No application-specific class, namespace, constant, endpoint, fixture row or business vocabulary is added to Foundgine.Core/Runtime/Providers/Extensions.

## Gaps and verification status from this audit

- The repository has parallel C# and Java federation implementations, but no federation-specific test files were found under `src/federation` in this archive.
- Runtime already has YAML compilers, integration plans, relationship stitchers and operation executors in both languages.
- The C# federation project references `Foundgine.Workflow` and `Foundgine.Runtime`; the Java federation project consumes the equivalent generic workflow APIs from `foundgine-core`. The planner already calls the generic lexical grounder/composer. This is strong evidence to reuse those APIs rather than move the current planner wholesale.
- `FoundgineYamlRelationshipStitcher` already exists in both languages and explicitly operates on authorized/projected rows. Cross-domain identity resolution should compose with this invariant, not bypass it.
- Temporal process contracts already exist in both languages. C# and Java `FoundgineProcessStep` constructors/validation are not identical; parity must be tested before extending them.
- This audit environment has Java but no `dotnet` or `mvn` executable. No build or test result is claimed.

## Implementation sequence

1. Add a shared federation declaration schema and normalized document shape to YAML v1, preserving the existing root/include/fingerprint behavior.
2. Implement the same compiler validation and immutable compiled-plan records in C# and Java Runtime.Configuration.
3. Add identity-anchor and cross-domain relationship validation, then plan projection using existing semantic metadata and grounding APIs.
4. Add generic execution bindings only for gaps not covered by existing operation handlers and Temporal activities.
5. Remove sample-only wrappers around generic compilers; keep the federation-specific loader only as the C#/Java parity harness for the in-memory sample.
6. Adapt the compiled workflow plan to existing Temporal process/activity contracts.
7. Move in-memory domains and CLI into sample tooling; retire duplicate parser and duplicate orchestration code after conformance parity.
8. Add shared YAML fixtures and differential C#/Java conformance tests, including authorization denial, stale fingerprints, identity mismatch, unavailable domains and one-cardinality violations.

## Checkpoint 2 implementation update

Status: generic federation ownership/identity/relationship compiler implemented in both Runtime source trees; shared YAML fixture and JSON Schema extension added. Build verification remains pending because this execution environment has no .NET SDK or Maven installation.

| Artifact | Change |
|---|---|
| `src/csharp/Foundgine.Runtime/Configuration/FoundgineYamlFederationCompiler.cs` | New provider-neutral compiler and normalized plan records. |
| `src/java/foundgine-runtime/.../FoundgineYamlFederationCompiler.java` | Java equivalent. |
| `src/java/foundgine-runtime/.../FoundgineYamlFederationPlan.java` | Immutable Java plan records. |
| `src/conformance/configuration/schema/foundgine.schema.json` | `extensions.foundgine.federation` declaration schema. |
| `src/conformance/configuration/valid/federation.yaml` | Shared two-domain ownership, identity-anchor and relationship fixture. |
| C# and Java configuration compiler tests | Positive compilation/plan assertions and negative wrong-owner anchor assertion. |

The general YAML compiler now invokes the federation compiler whenever the extension is present. The federation compiler checks unknown fields within its own namespace. The extension deliberately does not yet compile workflow definitions, event capture/outbox/inbox declarations, or provider endpoint bindings; those remain subsequent porting work. Existing SupplyChain Advanced YAML is unchanged in this checkpoint.

## Checkpoint 3 implementation update

The federation compiler now also exposes `CompileExecutionPlan` in both languages. This composes the validated federation ownership graph with the existing `FoundgineYamlActivationPlan` and `FoundgineYamlIntegrationPlan`; it does not introduce a second endpoint resolver or provider binding system. The result groups activated model-version bindings by owning domain and retains the existing integration plan for DB/API sources, HTTP endpoints, operation policies, hooks and mappings.

A conformance test now asserts that the Finance-owned `BillingAccount@v1` model is grouped under Finance and reuses the existing DB source binding. A wrong-owner identity anchor remains a negative compilation case. Full .NET/Maven execution is still pending tool availability.

## Checkpoint 4 implementation update

Federation workflow declarations are now accepted under `extensions.foundgine.federation.workflows` and compiled into provider-neutral workflow requirements. The plan captures the declared intent, subject identity/domain/capability, participating domains, execution mode/combine policy/step limit, and output projection. Compilation validates identity/domain references, subject ownership, participating-domain references, supported execution policy values, and non-empty output projections. It does not execute the workflow or embed application-specific activity code. The Temporal adapter remains the next checkpoint and must consume this compiled plan through the existing Temporal process/activity contracts.


## Checkpoint 5 implementation update — Temporal plan adapter

The C# Temporal extension now adapts a validated `WorkflowIntentComposer.Plan` to the existing generic `FoundgineProcessDefinition` contract through `FoundgineTemporalPlanMapper`. Dispatch remains host-owned: `IFoundgineTemporalPlanBindingResolver` must explicitly bind each grounded subworkflow to a registered `IFoundgineTemporalOperation`, with optional compensation, approval and integration settings. No operation name is inferred from a semantic model/service/subworkflow identifier.

The adapter preserves grounded provenance (domain, subworkflow/version, service, dependencies, capabilities, required claims and metadata fingerprint) in the activity request/context. An overload also accepts the compiled `FoundgineYamlFederatedWorkflow` declaration and carries its subject, allowed domains, execution/combine policy, step limit and output projection into the process/activity context. The adapter rejects steps outside declared domains or above the configured step limit. The projection is retained as declarative context; Temporal does not itself perform business projection or cross-domain stitching. It pins the plan's domain metadata snapshots on the process definition; `FoundgineProcessWorkflow` compares those snapshots with activity-discovered metadata before executing any operation and rejects stale plans. This reuses the existing Temporal workflow/activity engine and keeps Runtime free of Temporal dependencies.

Added mapper tests cover explicit mapping, missing mapping, fingerprint mismatch and forward-dependency rejection. Verification is source-level only in this environment: .NET SDK is unavailable, so C# compilation and xUnit execution have not been performed. Java Temporal parity remains outstanding; do not treat this checkpoint as cross-language Temporal parity.
