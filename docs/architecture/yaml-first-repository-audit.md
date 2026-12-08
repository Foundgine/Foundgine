# YAML-First Architecture — Repository Assessment

**Assessment input:** `Foundgine(3).zip` supplied on 2026-12-09
**Target described by the implementation plan:** `simplify-fluent-conf-api`
**Assessment status:** Source-tree inspection completed; branch identity and Git history could not be verified because the ZIP contains no `.git` directory.

This document records what is present in the supplied source tree and the implications for the YAML-first plan. It does not claim that unimplemented target features already exist.

## 1. Executive result

The repository has the correct central foundation for YAML-first configuration: both language implementations already have fluent configuration frontends that compile into the existing `MetadataRegistry`. The existing semantic discovery, model catalog/versioning, authorization, planning, ExecutionIR, provider and workflow infrastructure should be reused.

The supplied tree does **not** contain an established unified YAML schema/compiler, declarative API-operation model, or general registered-service binding architecture. Those are additions, not migrations of an existing YAML subsystem.

The implementation should therefore add a YAML frontend that normalizes into existing configuration/metadata contracts. It must not add a second registry, semantic model, version catalog, service container, or execution pipeline.

## 2. Repository identity and module map

The ZIP has no `.git` directory or branch metadata. Its contents cannot prove that it was exported from `simplify-fluent-conf-api`; verify the branch and commit in the working Git checkout before merging changes.

Relevant modules in the supplied tree:

| Concern | C# location | Java location |
|---|---|---|
| Core semantic contracts and configuration | `src/csharp/Foundgine.Core` | `src/java/foundgine-core` |
| Runtime, authorization, hosting, versioned runtime | `src/csharp/Foundgine.Runtime` | `src/java/foundgine-runtime` |
| Providers and storage adapters | `src/csharp/Foundgine.Providers*` | `src/java/foundgine-providers` |
| Framework/DI integration | .NET host DI in Runtime and provider/extension projects | `src/java/foundgine-spring` |
| AOT generation | `src/csharp/Foundgine.Providers.Aot.Generator`, `Foundgine.Providers/Aot` | `src/java/foundgine-aot-generator` |
| Temporal/workflow | `src/csharp/Foundgine.Extensions.Temporal`, `Foundgine.Workflow*` | `src/java/foundgine-workflow` |
| GraphQL | `src/csharp/Foundgine.Extensions.GraphQL` | extension/provider integrations to be checked for exact parity |
| Shared conformance | `src/conformance` and language tests | `src/conformance` and language tests |

The actual repository has more modules than the simplified package map in the plan. In particular, Workflow, Workflow.Compilation, Spring, LangChain4j, Migrations and separate provider projects already exist. Do not collapse or duplicate them to fit the proposed table.

## 3. Existing configuration lifecycle

### C#

Primary files:

- `src/csharp/Foundgine.Core/Semantic/Configuration/FoundgineModel.cs`
- `src/csharp/Foundgine.Core/Semantic/Configuration/FoundgineModelCompiler.cs`
- `src/csharp/Foundgine.Core/Semantic/Configuration/ConfigurationDefinitions.cs`
- `src/csharp/Foundgine.Core/Semantic/Metadata/MetadataRegistry.cs`
- `src/csharp/Foundgine.Core/Semantic/Metadata/SemanticModelDiscovery.cs`

`FoundgineModel.Build()` collects a `FoundgineConfigurationContext`, validates extension features, calls `FoundgineModelCompiler.Compile`, applies mapping integration, registers semantic overlays/refinements and returns a `MetadataRegistry`. `BuildInto()` merges into an existing registry only after checking conflicts.

The five documented configuration concerns are:

1. Semantic entity configuration (`FoundgineModelConfiguration<TModel>`).
2. Persistence configuration (`FoundginePersistenceConfiguration<TEntity>`).
3. Semantic-to-storage entity mapping (`FoundgineEntityMap<TModel,TEntity>`).
4. Connection configuration.
5. Model-to-connection configuration.

Inline registration, identity maps, strict validation, overlays and traversals are also present. Runtime authorization is contributed through the configuration-context extension slot rather than making Core depend on Runtime.

### Java

Primary files:

- `src/java/foundgine-core/src/main/java/com/foundgine/core/semantic/configuration/FoundgineModel.java`
- `FoundgineModelRegistrar.java`
- `FoundgineConfigurationContext.java`
- `FoundgineModelCompiler.java`
- `src/java/foundgine-core/src/main/java/com/foundgine/core/semantic/metadata/MetadataRegistry.java`

`FoundgineModel.build()` collects the context, validates extensions, compiles with `FoundgineModelCompiler` into a new `MetadataRegistry` and returns it. `buildInto()` performs conflict checks before merging.

Java uses `FoundgineModelRegistrar` as the aggregate registration surface and `FoundgineModelBuilder<T>` as the per-entity builder; this naming difference is intentional and should not be papered over with duplicate APIs.

The Java fluent API includes semantic and persistence configuration, entity maps, connections, semantic overlays and traversal declarations. The repository's own configuration README documents a current parity gap: strict mode is C# only. Authorization/configuration parity is also tracked separately in `docs/implementation/fluent-authorization-migration.md`; the YAML work must use that documented status rather than assume parity.

## 4. Metadata and execution boundary

Both languages have an existing `MetadataRegistry` implementing the metadata catalog contract. It is the shared structural metadata representation consumed by semantic discovery and downstream planning/provider code.

The registry is currently a mutable registration/build-time object. The runtime has a separate semantic-model freeze/snapshot boundary. The YAML plan's phrase "freeze the MetadataRegistry" should therefore not be implemented literally without a specific need. Preferred lifecycle:

`YAML sources -> parse/validate -> normalized configuration -> existing model compiler/metadata registration -> semantic model -> existing freeze/snapshot -> existing authorization/planning/ExecutionIR/provider execution`.

The runtime must not parse YAML on ordinary requests.

Existing architectural boundary documented in the repository:

`Metadata -> semantic model -> authorization -> planning -> execution`.

Discovery and metadata describe structure; they do not grant caller authority. YAML authorization declarations must feed the existing authorization mechanisms and must never bypass host identity, tenant, warrant, policy, or provider-conformance checks.

## 5. Versioning already exists

Both implementations already contain versioned semantic-model catalogs and runtime catalogs:

- C#: `Foundgine.Runtime/Semantics/FoundgineModelCatalog.cs`, `FoundgineVersionedRuntimeCatalog.cs`, and `FoundgineOptions`/hosting registration.
- Java: `foundgine-runtime/.../semantics/FoundgineModelCatalog.java`, `FoundgineVersionedRuntimeCatalog.java`, and `FoundgineOptions`/service registration.

Both use named model labels, explicit default selection and `SemanticVersionSet` fingerprints. YAML entity/integration versioning must be mapped onto these existing model/version contracts, with a clear distinction between a human-readable model label and the semantic contract fingerprint. Do not create a parallel entity-version registry.

## 6. Current YAML, API integration and service-binding status

A repository-wide search of the supplied C# project files and Java POMs found no established YAML parser/compiler dependency or unified YAML schema. Java Core currently depends on Jackson Databind; the Maven parent manages Jackson versions. No Jackson YAML module is currently declared in the inspected Core POM or parent dependency management. C# Core has no external package references in its project file.

The supplied source tree does contain HTTP clients for specific capabilities (for example MCP and Elasticsearch-related clients), but the inspected Core/Runtime/Providers trees do not expose the general YAML-defined REST endpoint/operation/hook execution architecture described in the plan. Existing MCP support is protocol-specific; it is not proof of a general-purpose API integration engine.

No general registered custom-service contract keyed by YAML stable service IDs was identified in the inspected configuration/runtime paths. Host DI already exists and should remain responsible for constructing application services. The missing work is the stable Foundgine service identity/contract, registration validation and secure invocation through the existing execution lifecycle.

Entity classification (`DB`/`API`) is not represented as an established `EntityClassification`/`EntityKind` contract in the inspected Core/Runtime metadata. It is a proposed metadata extension and needs an explicit compatibility policy for existing metadata generated from fluent/attribute paths.

## 7. AOT and workflow reuse

Existing generators are present:

- C#: `src/csharp/Foundgine.Providers.Aot.Generator` and `src/csharp/Foundgine.Providers/Aot`.
- Java: `src/java/foundgine-aot-generator`.

Java's annotation processor emits `MetadataRegistry` construction. The YAML work should extend these existing generation pipelines or add YAML input to their established build-time flow. Do not create another generator framework or a generated registry implementation that competes with the runtime registry.

Existing workflow infrastructure is split across dedicated modules, not merely the Temporal extension. YAML workflow references should bind into those existing workflow/Temporal integration contracts. Temporal must remain optional for ordinary synchronous execution.

## 8. Compatibility and implementation risks

1. **Typed model dependency:** existing fluent compilers use CLR/Java model types and member selectors. YAML-only models need a deliberate generated-type or explicit type-binding strategy; string names alone cannot safely replace typed mapping and provider contracts.
2. **Structural versus integration metadata:** current `MetadataRegistry` is primarily structural metadata. API endpoints, hooks, service contracts and integration policies should be added as normalized metadata contracts only where required, without turning Core into an HTTP client or application service locator.
3. **Mutable registry versus immutable runtime:** preserve the existing registry-build and semantic freeze/snapshot lifecycle.
4. **Classification compatibility:** legacy fluent/annotation models currently have no explicit DB/API classification contract. Decide how old models behave before making classification mandatory.
5. **Version identity:** model label, entity version, YAML schema version and `SemanticVersionSet` fingerprint are distinct concepts. They must not be conflated.
6. **Security:** YAML may declare required claims/policies and credential references, but it cannot supply trusted principal/tenant identity or embed credentials/secrets.
7. **Cross-language drift:** strict mode and authorization parity are known existing gaps. YAML conformance should test semantic equivalence, and explicitly document language-specific implementation limitations until closed.
8. **Composition:** duplicate identity, version override, security weakening and service binding conflicts must be detected before activation. Environment overlays must not weaken security.
9. **Dependency placement:** avoid pulling YAML parsing libraries into the provider-independent Core assembly/module unless the design proves that is necessary. Prefer parser/loader dependencies at the configuration-host boundary while keeping normalized contracts language-neutral.

## 9. Recommended target architecture

Keep the existing pipeline and add a YAML frontend beside the fluent/annotation frontends:

```text
                  YAML files / resources
                           |
                           v
                   YAML parser + schema
                           |
                           v
                language-neutral config DTOs
                           |
                           v
             semantic validation + reference resolution
                           |
                           v
                normalized Foundgine config
                           |
              +------------+-------------+
              |                          |
              v                          v
       existing C# compiler       existing Java compiler
              |                          |
              +------------+-------------+
                           |
                           v
                 existing MetadataRegistry
                           |
                           v
             existing semantic discovery/build
                           |
                           v
             existing freeze/snapshot boundary
                           |
                           v
        authorization -> planning -> ExecutionIR
                           |
                           v
             existing providers and adapters
```

Custom service implementations are registered through the host DI system and resolved by stable service identity at the authorized execution boundary. They are not instantiated by the YAML compiler and YAML never names implementation classes as executable instructions.

## 10. Phase 1 deliverables and status

| Deliverable | Result |
|---|---|
| Architecture/module map | Completed from supplied source tree |
| Existing class/interface inventory | Key configuration, registry, versioning and host paths identified |
| Configuration lifecycle | C# and Java lifecycle traced |
| C#/Java parity assessment | Known differences and documented gaps recorded |
| Files requiring modification | Candidate areas identified; exact implementation files depend on Phase 2 contract decisions |
| Dependency/module impact | Parser dependencies and existing modules identified |
| Backward compatibility assessment | Main risks documented |
| Target Git branch verification | Not possible from ZIP; checkout metadata required |
| Build/test verification | Not run in this assessment |

## 11. Phase 2 decisions to lock before implementation

1. **YAML schema version:** version the document format independently of model/entity labels and semantic fingerprints.
2. **Typed model strategy:** define whether models are generated from YAML, bound to existing application types, or both. Preserve explicit mapping contracts.
3. **Classification:** add explicit normalized classification with a documented legacy compatibility mode; do not infer authority or classification from transport input.
4. **Versioning:** compile labels/defaults into the existing model catalog and keep semantic fingerprints independent.
5. **API execution:** define endpoint/operation/hook metadata and a provider-neutral execution contract; HTTP implementation belongs outside Core.
6. **Registered services:** define stable service IDs, contract versions, input/output schemas, cancellation, timeout, errors and host-DI resolution.
7. **Security:** reference existing authentication/authorization contracts; keep secrets and trusted identity outside YAML.
8. **Composition:** specify precedence, conflict rules, security monotonicity and deterministic fingerprint inputs.
9. **AOT:** define build-time YAML input and generated registration output using existing generators.
10. **Conformance:** add shared valid/invalid YAML fixtures and compare normalized metadata and execution decisions across languages.

## 12. Verification record

This was a static source inspection of the supplied ZIP. No .NET or Maven build/test command was run. The ZIP's lack of Git metadata means no branch or commit claim is made. Before implementation is merged, run the repository's prescribed narrow tests and then the full commands in `AGENTS.md`.


## 13. Phase 2 — unified YAML contract

Phase 2 has now produced the proposed v1 contract and shared fixture corpus:

- Normative specification: `docs/architecture/yaml-configuration-v1.md`.
- JSON Schema Draft 2020-12: `src/conformance/configuration/schema/foundgine.schema.json`.
- Shared valid/invalid fixtures and expected outcomes: `src/conformance/configuration/`.
- The contract separates schema version, domain version, entity implementation version, entity contract version, and semantic metadata fingerprint.
- API transport details are isolated under the namespaced `extensions.foundgine.http` adapter extension.

Local authoring-time validation completed for all 15 YAML fixtures: all parsed, the six valid examples and three schema-invalid examples matched their declared schema outcomes, and the remaining six schema-valid/semantically-invalid examples are reserved for compiler semantic validation. The Phase 3A compiler tests now consume this same corpus in C# and Java; actual SDK test execution remains pending because the required build tools are not installed in this environment.

Phase 3A has implemented YAML parsing, v1 structural/semantic validation, reference resolution, default normalization and canonical fingerprinting in both language Runtime modules. Shared C# and Java tests now consume the same valid/invalid fixtures and six canonical fingerprint golden values. The current compilers return normalized configuration documents; host activation and projection into the existing versioned metadata/registry lifecycle remain Phase 3B work.


## 14. Phase 3A — compiler front end

- .NET implementation: `src/csharp/Foundgine.Runtime/Configuration/FoundgineYamlConfigurationCompiler.cs`.
- Java implementation: `src/java/foundgine-runtime/src/main/java/com/foundgine/runtime/configuration/FoundgineYamlConfigurationCompiler.java`.
- Shared implementation notes: `docs/architecture/yaml-configuration-v1-implementation.md`.
- C# tests: `src/csharp/tests/Foundgine.Configuration.Tests/`.
- Java tests: `src/java/foundgine-runtime/src/test/java/com/foundgine/runtime/configuration/`.
- YAML parser dependencies are in Runtime only; Core has not acquired YAML parser dependencies.
- The compiler currently returns normalized descriptors and fingerprints. It does not yet register source bindings, operations, hooks or versioned model descriptors into `MetadataRegistry` or activate host services.
- Build/test status: not run in this environment because the .NET SDK and Maven are unavailable. Java syntax parsing was attempted, but compilation stops at missing Jackson dependencies.

## Phase 4 implementation update

The YAML v1 frontend now materializes selected model versions into the existing frozen `SemanticModel` in both .NET and Java. The compiler preserves stable entity/field identities, semantic scalar/object/collection types, explicit nullability, descriptive field classifications, aliases, and direct relationships. A YAML field classification is descriptive metadata and contributes to the semantic fingerprint when present; it does not authorize access.

The compiled model can be registered through the existing `MetadataRegistry` semantic-overlay mechanism and consumed through the existing `FromMetadata()` / `fromMetadata()` path. A helper also creates a one-release `FoundgineModelCatalog` using the YAML domain version label. This does not activate database/HTTP adapters, credentials, custom services, hooks, workflows, or operations; those remain host-owned activation requirements.

## Phase 5 — declarative DB/API integration compilation

Phase 5 has added a language-neutral integration-plan projection in both Runtime modules:

- .NET: `FoundgineYamlIntegrationCompiler` and `FoundgineYamlIntegrationPlan`.
- Java: `FoundgineYamlIntegrationCompiler` and `FoundgineYamlIntegrationPlan`.
- DB descriptors preserve selected model/version, host connection reference, schema/table, keys and property mappings.
- HTTP descriptors preserve selected API domain, host base-URL reference, authentication reference, endpoint method/path, query/header templates, request/response contract references, timeout, retry and idempotency metadata.
- Operation descriptors preserve model/version, operation type, endpoint/hook references, input/output contracts, required claims and execution policy references.
- Operation endpoints must be in the selected model's declared API source binding and domain.
- The HTTP extension schema and both front-end validators now require `baseUrlRef` and constrain methods, relative paths, and string-valued query/header maps.

The integration compiler projects these descriptors into Core's provider-neutral `IntegrationMetadata` and registers them in the existing `MetadataRegistry`, keyed by domain name/version. Duplicate release registrations fail instead of silently replacing metadata. This does not create a second registry. The compiler does not resolve `connectionRef`, `baseUrlRef` or `credentialRef`; it does not open database connections or send HTTP requests. Those remain host-owned. Actual provider/adapter dispatch must still occur through Foundgine's authorized operation and ExecutionIR lifecycle.

Phase 5 tests were added to both language test suites for Customer DB/API projection and explicit v1/v2/v3 source selection. The shared invalid corpus now includes `missing-api-base-url-ref.yaml`.

Verification in this environment: JSON Schema validation accepted all 6 valid fixtures and rejected 8 structurally invalid fixtures; the 2 remaining invalid fixtures are intentionally schema-valid and require semantic compiler rejection. The fixture manifest JSON/count passed. Customer DB/API source and endpoint ownership assertions passed against the shared YAML. The two new Java integration descriptor classes passed `javac` syntax/type checking against minimal Jackson/Foundgine API stubs. Full .NET and Maven builds/tests remain unrun because their SDK/build tools are unavailable here. No actual HTTP dispatch proof has been performed yet.


### Phase 6 implementation update — host service and hook bindings

The activation plan now includes hooks from the selected model versions. C# and Java provide `FoundgineYamlHostBindings` to register host-owned service contracts, lazy DI resolvers, authentication references, HTTP endpoint identities, hook identities and workflow identities. Activation preflight checks exact service contract versions and authentication type/credential references and rejects missing bindings. Service resolver callbacks are invoked only by explicit `ResolveService` calls, not during plan compilation or validation. Hook execution and operation dispatch remain unimplemented pending Phase 7.


## Phase 7 implementation update

Added `FoundgineYamlOperationExecutor` in C# and Java. It resolves exact operation/version metadata from the existing `MetadataRegistry`, requires a host-supplied authorization adapter, authorizes before handler lookup/dispatch, fails closed on denial or missing handlers, and returns the existing Core `ExecutionResult`. Tests cover successful dispatch and denial-without-side-effects. This is a guarded host-dispatch seam, not yet the complete CRM HTTP/custom-service/hook/DB end-to-end proof; concrete adapters and evidence tests remain required.

## Phase 8 implementation update

The integration compiler now carries YAML mapping declarations into Core `IntegrationMetadata` in both C# and Java. It validates unique mapping IDs, rejects ambiguous property/cross-entity targets, and requires transformation references to resolve to declared host service IDs. These declarations are not executed during compilation. Full request/response transform execution, multi-source relationship stitching, live authentication/claims propagation, and end-to-end integration activation remain future work; see `yaml-configuration-v1-implementation.md`.
