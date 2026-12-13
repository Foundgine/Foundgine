# src/platform: merged platform compiler and runtime contract status

## Repository integration checkpoint — 2026-12-11

The platform compiler is now integrated into the repository's normal contributor and CI workflow. Its Python compiler remains a build-time compiler/reference implementation; the C# and Java `Foundgine.Workflow` runtimes remain the production consumers of generated workflow mappings and domain metadata. No second workflow engine or provider execution path has been added.

Integrated:
- Added `src/platform/README.md` and `requirements.txt` with the single external dependency (`PyYAML`).
- Added repository README, contributor and AI-agent guidance, plus the generated repository map/index entry.
- Added `.github/workflows/platform-build.yml`: deterministic artifact drift check plus an isolated CI matrix for each Python test module.
- Added a Java build regression step that executes `CompiledSemanticWorkflowTest` against the generated Supply Chain workflow mapping, plus the domain-metadata grounding regression. C# E2E already copies the same generated workflow mapping into its test output.
- Added tracked generated outputs for Product Catalog (25 artifacts) and Supply Chain (24 artifacts), with `.gitignore` exceptions so deterministic compiler outputs remain source-controlled.
- Made `src/platform/run.sh` executable, added `--compile-only`, and isolated each test module in a fresh Python interpreter.
- Reconciled the Supply Chain model declarations with the intended semantic visibility: `PurchaseOrder.SupplierId` and `Supplier.TenantId` are internal (`semantic: false`); relationship joins continue to use those fields. Regenerated the compiled artifacts.
- Adjusted the CRM/ERP bridge tests to skip only the two enterprise-fixture comparisons when the CRM and ERP source YAML files are absent from a checkout. Cross-domain identity/ambiguity tests still run.

Verification in this checkout:
- `sh src/platform/run.sh --compile-only`: passed. Product Catalog fingerprint `f9ddc57b10e4df15dbb1a34bd5a0a8403f99468d042e7775c6a815b8cfb80eae`; Supply Chain fingerprint `f50eb6f21949db6d6c82fa7f80b621aed6bf7601431434b1f31c0e49400d20a7`.
- All 12 Python test modules passed when invoked individually; 113 test cases, with the two enterprise-fixture comparisons skipped because their source files are absent. The semantics module passes all 25 tests after the model visibility correction.
- A single monolithic unittest discovery run timed out in this execution environment. CI therefore runs each test module in a separate matrix job; do not report the monolithic run as passed.
- Java 21 direct compilation of all `foundgine-workflow` main/test sources passed; `CompiledSemanticWorkflowTest` passed against the actual generated Supply Chain artifact, and `IntentDomainMetadataGroundingTest` passed. Maven is unavailable, so the Maven reactor and Temporal SDK integration were not run. The .NET SDK is unavailable, so C# builds/tests were not run.

Remaining boundaries:
- The platform's Python stitching executor is a reference implementation, not a production executor.
- The compiler currently has documented v1 import inferences and known gaps below; these must not be treated as part of the runtime contract unless represented by schemas, tests and both language consumers.
- Workflow dispatch still requires host-owned authorization, security context, operation registration and Evidence projection. The platform compiler does not grant authority or execute provider operations.

---

# src/platform: work-in-progress status (checkpoint wip7)

Implements the "Unified Technical Architecture and Implementation Specification", phases 1-5 foundation.

Done:
- contracts/schemas: JSON Schema Draft 2020-12 for all platform contract kinds, now including Workflow and Composition (tools/write_schemas.py).
- registries: kinds, capabilities, protocols, extensions, 335-entry provider catalogue, 6 adapters (tools/write_registries.py).
- compiler/foundgine_platform: diagnostics, offline schema validator, YAML 1.2 loading, registry validation, shared
  property mapping, integration resolution, grounding compiler, deterministic driver + manifest, CLI
  (`python -m foundgine_platform compile ... [--v1 FILE...] [--v1-bind FILE...] [--check]`), reference grounding executor.
- v1_import.py: YAML v1 bridge with include merge (cycle detection), semantic sections, and (--v1-bind) db integrations via assets.
- relationships.py, vocabulary.py, workflows.py, composition.py: the five semantic passes. They run in dependency order after
  the grounding passes (relationship-and-correlation, vocabulary, workflow-mapping, semantic-composition, stitching-model).
- stitching_runtime.py: reference executor for stitching models (re-checks the fingerprint, runs fragments in waves, enforces
  bind/take/list limits, fetches internal join keys but never returns them). Behaviour reference for adapters, not a production runtime.
- Model identity: `domain.Name@version` is always unique; the unqualified `Name@version` works only while one domain declares it
  (CRM and ERP both declare Customer@v1). Otherwise it is ambiguous and diagnostics say to qualify it.
- tests/test_enterprise_bridge.py: the enterprise CRM and ERP YAML, compiled by the platform, agree with the committed enterprise
  vocabularies on entity names, keys, aliases and relationships (fields are not compared; the enterprise ones also use C#/Java
  persistence metadata).
- Registry: an unqualified Name@version that several domains declare (CRM and ERP both have Customer@v1) is ambiguous and must be
  qualified as <domain>.Name@version; relationships resolve inside their own domain first. tests/test_enterprise_bridge.py checks that
  the enterprise CRM/ERP YAML compiled here agrees with the committed enterprise vocabularies (names, keys, aliases, relationships).
- examples/product-catalog (25 artifacts) and examples/supply-chain (24 artifacts, baseline
  codegen/samples/supply-chain/definitions/supply-chain/advanced.yaml), both with committed generated/ artifacts.
- tests: unittest cases for all of the above. `./run.sh` checks both examples for drift, then runs everything.

Inferred, not specified (the platform spec text was never provided; these shapes come from the enterprise artifacts and the
supply-chain sample, so review them): vocabulary shape (foundgine.semantic-vocabulary.v1, default alias weight 80, sensitive/personal
fields internal unless `semantic: true`); composition limits (8 fragments, 50 list values, default take 100, from
scripts/semantic-vocabulary.py); Workflow and Composition contract fields; v1 import defaults (unversioned relationship target ->
highest version with a warning, snake_case columns, PostgreSQL 16 over postgresql-wire 3.0); artifact paths and shapes.

Provenance note: compiler.py, grounding.py, grounding_runtime.py and __main__.py were re-created in wip3 from the tests and the
existing modules; fingerprints differ from the earlier session's.

Not yet: adapters stay "preview"/"experimental" until conformance suites run against live servers. No production runtime for
stitching models (reference executor only); the Temporal-side consumer of the enterprise stitching-model is not bridged.

Known gaps against the contract-driven plan (see the conversation): workflow-kind integrations and correlation links (cross-domain
links are only possible through model relationships today); expanded v1 propertyMappings form ({column, nullable, validation});
model dimensions/measures/operations and operation policies; a separate provider manifest; automatic path resolution in compositions.

## WIP13 continuation: Services and mutation intent

Implemented in this working copy:
- Added the first-class `Service` contract and generated JSON schema.
- Added Service and Evidence registries, versioned typed Evidence schemas, and deterministic Service/Evidence manifests.
- Service compiler validates capability references, versioned input/output Evidence references, and optional integration/workflow bindings.
- Service implementation can bind to a host handler (complex synchronous/domain logic) or an existing compiled Workflow (long-running orchestration).
- Evidence compiler rejects duplicate field names and Service compilation rejects unresolved Evidence contracts.
- Added SupplyChain examples for workflow-backed supplier risk review and host-backed inventory replenishment.
- Added focused Service compiler tests and regenerated both committed platform example artifact sets.
- Fixed the v1 include bridge to accept nested `authorization` fragments; the SupplyChain compiler baseline now imports successfully.

Not yet implemented by this milestone:
- Natural-language intent interpreter and provider-neutral typed proposal contract.
- Natural-language mutation extraction wired to the existing semantic mutation planner/execution IR.
- Runtime validation of Evidence payloads against generated contracts at service dispatch boundaries.
- Runtime service discovery, authorization dispatch and host-handler registration generation.
- Generic Open Intent protocol registration for all C# and Java integrations.

The full platform test run did not finish within the execution window; focused contract, service, CLI/import and determinism suites passed. The remaining composition/stitching suite needs a separate run and investigation.
- Corrected SupplyChain semantic visibility for relationship/tenant keys: `PurchaseOrder.SupplierId` and `Supplier.TenantId` are internal fields while relationship joins continue to use the physical keys. Updated stale expectations in `test_semantics.py` to match the actual declared model contracts.
- `test_semantics.py` now passes all 25 tests, including the prior unreadable-field failure.


## WIP14 continuation: Cross-domain workflow metadata and lexical grounding

Implemented in this working copy:
- Added generated `IntentDomainMetadata` and `ActivityMetadataEnvelope` JSON schemas.
- Added deterministic per-domain metadata compilation at `services/intent-domain-metadata.v1.json`, with stable SHA-256 fingerprints.
- Metadata includes all semantic models, versions, public semantic fields, model/property/relationship aliases and normalized weights, integrations, mutation capability declarations, Services, and semantic subworkflow records.
- Added `intent.examples`, `intent.terms` and `intent.aliasWeights` to Workflow contracts; Service intent aliases also accept explicit weights. Host-backed Services can declare their owning semantic `domain`.
- Workflow contracts are emitted as independently discoverable subworkflows. Cross-domain workflow metadata carries the model/domain references and service links.
- Added deterministic weighted workflow lexical ranking to the platform compiler runtime, C# Workflow and Java Workflow libraries. It reports candidate, ambiguous and unmatched outcomes plus evidence and score margin; it never authorizes or dispatches.
- Added activity metadata envelope DTOs/factories in C# and Java; factories validate that referenced model/service/subworkflow/Evidence versions exist in the metadata snapshot. Added a C# HTTP metadata client and a Java discovery-client SPI for use from Temporal Activities.
- Added C# Temporal host-owned domain API registration (`AddDomainApi`) and a discovery activity. Domain snapshots are returned from the activity and become part of Temporal workflow history; discovery validates the configured domain identity and fingerprint.
- Added Java domain API catalog and discovery activity boundary, wired into the in-process reference engine. The Java workflow context now requires an explicit discovery implementation instead of silently defaulting to an empty catalogue.
- Integration-bound process steps can declare their integration identifier. Their operation context receives that identifier, and the workflow fails closed unless the activity returns an envelope whose integration, domain, fingerprint, metadata version and referenced contracts match the pinned snapshot.
- Added SupplyChain workflow/service aliases and tests for generated metadata, weights, subworkflow publication and grounding.
- Added `WORKFLOW-DOMAIN-METADATA.md` documenting the endpoint contract, ranking, Temporal determinism and security boundaries.

Verification in this working copy:
- `test_domain_metadata.py`: 9 passed, including a CRM+ERP cross-domain Service/Subworkflow fixture and metadata/envelope schema validation.
- `test_services.py`: 6 passed.
- `test_contracts.py`: 11 passed.
- Java Workflow main and test sources compile with JDK 21; `IntentDomainMetadataGroundingTest` passes.
- After the Temporal discovery increment, Java Workflow main sources compile again with JDK 21.
- `test_domain_metadata.py`, `test_services.py`, `test_grounding.py`: 24 passed, 7 subtests passed.
- Maven and .NET SDK are unavailable in this environment, so Java Extensions tests and C# Temporal build/tests could not be executed.
- Product Catalog generated artifacts: 25; SupplyChain generated artifacts: 24.

Still required before describing this as a complete runtime feature:
- ASP.NET Core and Spring host adapters that serve the generated catalogue at `/.well-known/foundgine/domain-metadata`. The route and wire contract are defined; framework endpoint registration is not yet wired.
- A production Java Temporal SDK adapter that records the discovery activity result in workflow history; the current Java implementation provides the activity SPI and in-process reference engine.
- Dynamic requirement decomposition, cross-domain dependency solving and subworkflow composition wired to the natural-language intent interpreter. Current grounding ranks candidates for interpreted requirement phrases; it does not infer the requirements itself or compile the final graph.
- Migration of existing integration operations to declare their integration identifier and produce the required activity envelope. The workflow now enforces the envelope for steps that declare an integration, but existing operation registrations have not all been migrated.
- Full capability, authorization, tenant, Evidence, mutation and version compatibility checks at dispatch, plus explicit metadata-drift/replanning policy.

## WIP16 continuation: Cross-domain requirement decomposition and plan compilation

Implemented in this working copy:
- Added provider-neutral `IIntentRequirementInterpreter` (C#) and `IntentComposition.Interpreter` (Java) boundaries. AI-backed interpreters must execute in a Temporal Activity or another non-replay host boundary.
- Added a typed requirement proposal containing stable local IDs, exact original-intent source spans and explicit dependency references.
- Added strict proposal validation: source text must match exactly, spans cannot overlap, identifiers must be unique, dependencies must exist and be unique, self-dependencies are rejected, and dependency cycles are rejected.
- Added a deterministic cross-domain plan compiler that grounds every requirement against all supplied domain metadata snapshots. A matched business Service must resolve to exactly one published semantic Subworkflow through its service declaration or workflow implementation reference; host-backed services without a published subworkflow are not dispatched by this path. Direct Subworkflow matches are also supported. Model candidates remain evidence and cannot become dispatch targets.
- The compiler rejects unmatched or ambiguous executable candidates rather than best-effort selecting them.
- Compiled steps always target a semantic Subworkflow and retain the originating Service (when matched), domain, subworkflow version, required capabilities/claims, Service input/output Evidence references, explicit dependencies and the selected domain metadata fingerprint. Subworkflow model references are validated against the discovered metadata snapshots.
- The plan pins sorted domain metadata versions/fingerprints and a SHA-256 fingerprint of the original intent. Stable topological ordering preserves declared dependency semantics.
- Added C# and Java regression coverage for CRM+ERP composition, dependency ordering, pinned metadata, invented source text, unknown dependencies and dependency cycles.
- Added `INTENT-DOMAIN-WORKFLOW-COMPOSITION.md` with the provider, replay, security and dispatch boundaries.

Verification in this working copy:
- Java Workflow main and test sources compile with `javac --release 21`.
- `IntentDomainMetadataGroundingTest`: passed, including cross-domain plan composition and proposal rejection cases.
- Existing Java workflow stitching conformance fixture: 86 passed, 0 failed.
- C# tests were added but could not be compiled or run because the .NET SDK is unavailable in this environment.

Still required before describing this as dynamic Temporal execution:
- Implement and register a production AI requirement-interpreter provider inside a Temporal Activity.
- Wire domain metadata HTTP discovery into the Java Temporal SDK worker and persist complete immutable metadata snapshots in the plan/history.
- Add a generic domain capability dispatcher that routes selected Service/Subworkflow steps to registered domain queues and validates activity envelopes against the pinned snapshots.
- Bind typed Evidence outputs to downstream inputs and validate Evidence payloads, not just Evidence references.
- Add capability authorization, tenant isolation, mutation safety, concurrency, retries and compensation validation at dispatch.
- Add explicit metadata drift and replanning behavior, plus Temporal replay tests for the complete dynamic path.

## WIP19 — compiled semantic workflow execution

- Added Workflow-level input Evidence references and declarative `where` bindings from semantic model fields to input Evidence fields.
- Compiler validates the input Evidence contract, readable model filter fields and Evidence field references; workflow-backed Services must use the exact same input Evidence name/version as their Workflow.
- Supply-chain `supplier-risk-review` now filters `Supplier.Name` from `supplier-risk-review-request.supplierName`; it no longer compiles to an unbounded supplier root read.
- Added C# and Java compiled workflow catalog/execution contracts that consume `workflow-mappings.v1.json`, enforce dependency waves, per-step authorization, declared input binding, relationship key propagation (including compiler-generated non-public join fields), row/field limits and empty-parent short-circuiting.
- The runtime remains provider-neutral: host operation executors must call Foundgine's existing semantic operation/provider pipeline. The generic executor does not execute SQL or create provider adapters.
- Business output Evidence projection remains host-owned and explicit.
- Verification for this increment: all 12 platform test modules passed when run in isolated groups (113 tests and 75 subtests); generated product-catalog and supply-chain artifacts passed compiler `--check`; Java 21 workflow sources/tests compiled, compiled semantic workflow regression passed, metadata grounding regression passed, and stitching conformance reported 86 passed / 0 failed. A single combined full-suite run timed out during the semantics module after reaching approximately 70%, so the isolated module runs are the completed evidence rather than a claimed clean monolithic run. The .NET SDK and Maven are unavailable in this environment; C# and Temporal SDK builds/tests remain unverified.
