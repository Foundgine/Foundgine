> Historical checkpoint log from the 2026-12-11 working archive. Its paths, toolchain notes and status statements describe that earlier checkout and are not current acceptance status. Use the root `IMPLEMENTATION-PLAN-enterprise-platform.md` and `OUTSTANDING-WORK.md` for the supplied 2026-12-13 baseline.

# Outstanding work (checkpoint 24)

Compiled from IMPLEMENTATION-PLAN-yaml-v1-core.md (sections 6-8), the sessions so far and this
checkpoint's own state. The current sandbox has Java 21 but no Maven, no JDK 27 and no .NET SDK;
network access is unavailable. SDK-dependent verification remains pending.

Next platform track (Phase 1 slice 1 done in the Python reference; Java compiler written but uncompiled (needs `mvn test`, see CHANGELOG); C# compiler and sample migration open, see `docs/architecture/yaml-configuration-platform.md`): `IMPLEMENTATION-PLAN-declarative-model-platform.md` (YAML v3, canonical IR,
generated entities + EF Core configurations/DbContext/migrations, outbox/inbox, Kafka sync, composite projections, Redis).

## A. Blocked on a toolchain (nothing to write, only to run)
1. `dotnet test` (.NET 10) on all C# test projects; Semantics suite first (460 facts, 17 theories).
2. `mvn test` (JDK 27) for foundgine-runtime and the other Java modules. Earlier sandbox: 521/521 on JDK 21 without Maven.
3. `scripts/workflow-conformance.sh` end to end: Java, Python reference, C#, then the diff.
4. Everything needing the Temporal SDKs: both CustomerFulfilmentWorkflow adapters, OpenIntentStitchWorkflow
   and its replay test, Foundgine.Workflow.Temporal, the worker, and the C# to Java e2e.
5. CRM/ERP host tests; `OrderToCash.Checks` was 6/6 earlier, rerun after any change.

## B. Offline harness (tools/offline-harness, all uncompiled)
6. Compile XunitShim.cs and Main.cs; fix overload ambiguities (Equal, Throws) and nullable warnings.
7. Recreate scratch files that never reached the repo: patched MutationRecovery.cs, LockShim.cs.
8. Retarget a net8 copy of Foundgine.Core (repo targets net10); fetch YamlDotNet 16.3.0 sources.
9. Confirm DiShim.cs still builds; check other test projects for DI features beyond singletons.
10. DONE offline (item23-wip29): `tools/offline-harness/run-semantics.sh` runs C# test projects on .NET 8 with the shims. Semantics 584/0, Planning 198/0, Configuration 92/0, Intent.Json 10/0, Security.Tests 168/0 (including the real child-process ledger tests). A real `dotnet test` on .NET 10 (item 1) is still open for all of them. Not runnable offline: every project that references Foundgine.Providers (needs EF Core, Npgsql, ModelContextProtocol and Microsoft.Extensions.AI from NuGet) and HighAssurance.Tests.
10a. DONE (item23-wip29, not restored here): .NET 10 restore failed with NU1903 (warnings as errors) for GraphQL.HotChocolate.Tests and the three CoffeeBeanery benchmark projects: transitive `Microsoft.Bcl.Cryptography` 10.0.2 is flagged by GHSA-jhxf-6qff-p2jg (CVE-2026-128145, affects 10.0.0-10.0.15, patched 10.0.16). Pinned 10.0.16 directly in those four csproj files and in the five other JwtBearer 10.0.14 projects outside the solution (HotChocolate.SupplyChain.BenchmarkApi and the four Shop projects). The cause is inferred from which projects failed (all on JwtBearer 10.0.14; the 10.0.0 projects did not), not from a dependency graph. Confirm with `dotnet restore Foundgine.sln` and `dotnet list package --vulnerable --include-transitive`; other projects may surface the same advisory, and the pin can go once the upstream packages move.

## C. Code and generated artifacts still to write
10b. `Foundgine.Providers.Kafka` (C#, CDC via Debezium, no outbox) is written but never compiled or run (no .NET SDK, Docker or Kafka Connect here): `dotnet build Foundgine.sln`, `dotnet test` for `Foundgine.Kafka.Tests` (the guard integration tests need Docker), then verify both connector configs against a real Connect cluster and the Debezium version in use (notably the JDBC sink `collection.name.format`). Java port, docs page, generator support (mappings from YAML `sync` sections) and plan phases 6-7 behaviour (origin filtering does not apply to CDC, reconciliation, composite projections) remain open.
11. SupplyChainWorkflowMetadata.g.cs and supply-chain.workflow-model.v1.json (only the CRM pair exists in
    src/enterprise/foundgine/generated); until then the generator's --check reports them missing.
12. DONE (YAML failure-evidence checkpoint, Java): option (a), as a hook. `activity` and `fanOut` take `onFailure: <hook>`, called
    with `{failures: [{index, type}]}` (type only) before the failure propagates; `fanOut` settles every item and fails with the
    lowest-index failure. `StitchHooks` binds `stitch.failed` to `StitchSession.readFailed`; `customer-fulfilment.yaml` uses it
    and exposes `stitchEvidence` through a query hook. Both Temporal paths name errors with `FailureTypes`. Verified by
    `StitchEvidenceParityTest` (byte-identical evidence on both paths, replay and reverse completion) and new conformance
    vectors. Still open: the C# interpreter (item 15) must implement `onFailure`, settle-all `fanOut` and query hooks
    when it is written; and the Temporal-SDK compile/run of `FailureTypes`, `TemporalPlanRuntime` and the handwritten change (item 4).
14. CLOSED (checkpoint 14 audit): not a gap. OpenIntentStitchWorkflow interprets an OpenIntent.Plan of fragments, while StitchSession
    works on a WorkflowModel + ExecutionGraph; they are different inputs. Checkpoint 7 gave the workflow its own evidence
    (IntentStitchEvidence, foundgine.intent-stitch-evidence.v1, stitchEvidence query). The plan's section 6b 'Open' note predates that.
15. C# interpreter and C# hooks counterpart for the native plans (open since the Java Temporal adapter work).
    IN PROGRESS (checkpoint item15-wip10). FIRST .NET BUILD DONE (SDK 10 from apt, NuGetAudit off because nuget.org is unreachable): the four SDK-free plan projects build, `scripts/plan-conformance.sh --dotnet` passes (100 conformance vectors; 7 evidence cases x forward/replay/reverse, byte-identical to Java). Fixes it needed: `Values.IsList` pattern (CS8121) and `OrderToCashWorkflowModel` (C#) now reads `crm.vocabulary.v1.json` like Java instead of `CrmWorkflowMetadata.g.cs`, which omits relationships declared only in crm.yaml (model digest differed). `generated/CrmWorkflowMetadata.g.cs` and its generator are now unused by the sample (decide whether to retire them). Also run: `OrderToCash.Checks` (its fake rows were stale: missing ErpShipmentId, ErpInvoiceId, DueAt; result is nested under the link name; the erp customer read with take 1 is reported truncated by design, as in the Java vectors, so the check now expects exactly n1) and `Foundgine.Workflow.Checks`, both pass. `scripts/workflow-conformance.sh` passes in both languages (89 passed, 0 failed, "Java and C# produced identical output"); offline, run it as `NuGetAudit=false scripts/workflow-conformance.sh` (MSBuild reads the environment variable). An earlier 88-vs-89 count was a hand-run that omitted the generated `crm.workflow-model.v1.json`. CI now runs `scripts/plan-conformance.sh` (both CI files). `DriftCheck` now compares relationships too and FAILS `workflow-conformance.sh` today: the generated CRM metadata (`CrmWorkflowMetadata.g.cs`, `crm.workflow-model.v1.json`) lacks `Customer.integrationMappings`, `Customer.returns`, `Quote.returns`, `ReturnRequest.lines`, declared only in crm.yaml. Fix the generator (or retire the generated CRM files; Supply Chain shares the generator) to turn it green. NOT compiled: `Enterprise.Orchestration.Plan.Temporal`, the worker and `Foundgine.Workflow.Temporal` (need the Temporalio package from nuget.org). `temporal/dotnet/Enterprise.Orchestration.Plan`
    is the SDK-free C# port of the Java plan core: `Failures.cs`, `PlanRuntime.cs` (async `IPlanRuntime`, `IPlanHooks`),
    `Values.cs`, `PlanJson.cs`, `Expr.cs` and now `PlanInterpreter.cs` (onFailure, settle-all fanOut, query hooks, node for node
    with the Java twin). `Enterprise.Orchestration.Plan.Conformance` runs `contracts/workflow-conformance` against it (same vector
    format and output as the Java runner). `Enterprise.Orchestration.Plan.Hooks` has `CustomerToCashHooks` (cash.*) and `StitchHooks` (stitch.*, over the C# `StitchSession`).
    `WorkflowJson.Canonical` now writes `JsonElement` (the fix for rows deserialized by System.Text.Json).
    Cross-language evidence: Java generates `contracts/stitch-evidence/customer-fulfilment.v1.json` (7 lifecycles: completed, skipped,
    failed root read, one and two failed reads in a wave, rejected malformed answer, rejected too many rows) with
    `StitchEvidenceVectors` (test dir; `--check` fails when the file is stale). `Enterprise.Orchestration.Plan.Hooks.Checks` runs the
    C# plan path (interpreter + `StitchHooks`) on every case forward, as a replay and with each wave completing in reverse, and
    requires the canonical evidence to equal Java's byte for byte and to pass `StitchEvidence.Verify`; it also checks
    `WorkflowJson.Canonical` on `JsonElement`. `scripts/plan-conformance.sh [--java|--dotnet|--regenerate]` runs it all.
    Verified here (Java 21, no Maven): plan conformance 100 vectors, 0 failed; evidence vectors current; the independent Python
    reference (`scripts/stitch_evidence_reference.py`) verifies all 7 Java logs with no problems and re-derives identical canonical text.
    Temporal .NET adapter (written, never compiled): `Enterprise.Orchestration.Plan.Temporal` has `TemporalPlanRuntime`, the dynamic
    `PlanWorkflow` (`[Workflow(Dynamic = true)]`, interpreter built in a `[WorkflowInit]` constructor so a signal sent with the start
    reaches it), `PlanRegistry` and `NativePlans`; the C# fulfilment worker (`temporal-adapter-worker`) serves
    `CustomerFulfilmentWorkflow` from its plan when `FOUNDGINE_NATIVE_PLANS` names it (`FOUNDGINE_WORKFLOW_IR` points at the IR; off by
    default). A C# worker is not required to listen on the plan's declared task queue (it has its own), unlike Java. New shared
    `FailureTypes` (temporal-adapter) names a failure like the Java rule, dropping .NET's `Exception` suffix; the handwritten C#
    workflow used `TimeoutFailureException` where Java records `TimeoutFailure`, so it now uses `FailureTypes` too.
    Still to do: compile the Temporal-dependent projects (expect compile fixes; assumptions to check first: `[WorkflowInit]` with `IRawValue[]` on
    a dynamic workflow, `ActivityOptions.CancellationToken = CancellationToken.None` meaning detached, STJ writing
    `OrderedDictionary<string, object?>`), `scripts/plan-conformance.sh --dotnet`, a Temporal test-server run of the C# plan path
    (time-skipping, as `CustomerToCashTemporalTest` does in Java) and a replay check of the handwritten vs native C# workflow. (Item 23 is done; the Temporal compile needs the `Temporalio` NuGet package, unreachable from the sandbox: nuget.org fails with NU1301, and apt has no .NET Temporal SDK.) BotNegotiation is hosted by the Java worker, so no C# negotiation hooks.
16. Verify the generated stitching-model integration end to end. Checkpoint 15 now generates
    `contracts/semantic/stitching-model.v1.json` from the validated composition and domain vocabularies, and the Java
    Temporal worker loads that single versioned artifact through `ComposedVocabulary.load()`. A model-loading test is
    added but could not be run without Maven/Temporal dependencies. Next gate: Java/Temporal SDK compile, workflow replay
    tests, then the matching C# loader and cross-language fingerprint conformance.
17. Complete the business-result projection on top of the read-only stitch plan: invoice/payment joining and
    outstanding/overdue calculation must use payment facts (not infer balance from invoice `Status`), with a deterministic
    workflow-time snapshot and a host-owned transformation contract. The current concept explicitly says invoice rows are
    issued-invoice facts only; it does not claim to calculate outstanding balances.
18. Complete cross-language stitching parity: generated-model fingerprint vectors, transformation activation, bounded fan-out,
    cancellation/timeouts/tracing, and the Java/C# Temporal adapters. Keep each domain's authorization at its own activity.
19. CLOSED (checkpoint 14 audit): plan sections 3, 4, 7 and 8 record the C# and Java cores as done and verified (C# fixtures 6/6 and 14/14; Java 521/521 on JDK 21). The v1 docs exist (docs/architecture/yaml-configuration-v1*.md); the `classification:` hits in sample YAML are property-level data classification, valid in v1. What remains is only the 'Not done' list in plan section 5: Maven and xunit runs, .NET 10 / JDK 27, CompileEmbedded / compileResource loading, CRM/ERP host tests (covered by A).

23. DONE (item15-wip25): a cardinality-ONE read that returns exactly one row per bound key is complete, not truncated (Java and C# `StitchSession`; evidence vectors regenerated from Java; three cases added to `workflow-stitching.v1.json`). Verified: Java 92/92 and C# 92/92 with identical runner output; Python reference 43/0; C# plan vectors 100/0 and C# evidence reproduction 7/0 (the old evidence file fails it). C# was run on the .NET 8 SDK from apt (`apt-get install dotnet-sdk-8.0` works here) in a scratch copy: net10.0 -> net8.0, `IsAotCompatible` removed (needs NuGet), `global.json` not used, and a scratch `OrderedDictionary<,>` shim (a .NET 9 type). The repo is unchanged by this; a real .NET 10 run is still item 1. Known limit: with `take: 1` a second matching ERP customer for the same CRM id is not visible.

## D. Housekeeping
20. DONE (checkpoint 13): repo index regenerated (`python tools/generate-repo-index.py`, --check passes). Rerun after any further file changes.
21. DONE (checkpoint 13): plan status line updated.
22. Confirm Java Temporal adapter pieces (TemporalPlanRuntime, PlanWorkflow, PlanRegistry,
    CustomerToCashTemporalTest) compile against the real Temporal SDK.

## E. Offline checks run in checkpoint 13 (Python only)
- `stitch_evidence_reference.py check`: 43 evidence cases checked, 0 failed.
- `semantic-vocabulary.py`: CRM, ERP and composition vocabularies ok.
- `validate-contracts.py` could not run: the `jsonschema` package is not installed here.
- Item 11 (supply-chain generated files) stays open on purpose: the generator output is derived by running
  C# over SupplyChainModel, and `--check` compares byte for byte, so hand-writing it would risk false drift.

## F. Checkpoint 15 verification

- `python3 scripts/validate-all.py`: passed; CRM/ERP YAML compilation, JSON contract validation, semantic vocabulary + generated stitching-model drift check, and 7 workflow plan validations.
- `python3 scripts/stitch_evidence_reference.py check foundgine/conformance/workflow-stitching.v1.json`: 43 cases checked, 0 failed.
- `python3 tools/generate-repo-index.py --check`: passed (the index was regenerated after these changes).
- Archive integrity: the updated repository ZIP passed `unzip -t`.
- Not run: Maven/Temporal Java tests, .NET tests, Docker/E2E. This environment has no Maven or .NET SDK, and Java 21 is below the repository's JDK 27 target.


## G. Checkpoint 16: YAML-generated persistence mappings

- CRM: `persistence.yaml` now explicitly maps every property to a column. `generate-persistence-model.py` emits `CrmPersistence.g.cs` for the eight semantic CRM entities; `CrmModel` invokes it. The generated Foundgine persistence declarations include table/schema, key and column mappings. `CrmStorage` remains responsible for SQL Server constraints, indexes, foreign keys, lengths/precision and EF-only entities.
- ERP: `persistence.yaml` now explicitly maps all 12 entity classes, fields, columns and composite id classes. The generator emits `META-INF/orm.xml`, and Spring JPA loads it. The mapped Java classes no longer duplicate physical table/column/key annotations; they retain entity identity and application behaviour. Database-generated `updated_at` fields remain non-insertable.
- The generic `persistence-model.v1.json` remains a provider-neutral descriptor for all 25 CRM/ERP entities. Code-generation-only Java metadata is filtered out of the Foundgine integration YAML by `compile-enterprise-yaml.py`.
- `semantic-vocabulary.py` now reads CRM persistence declarations from the generated C# file while still checking that `CrmModel` invokes it.
- Verification: `python3 scripts/validate-all.py` passed; 10 persistence unit tests passed; generated artifact drift check passed.
- Not run: .NET 10 build/tests, Maven/JDK 27 build/tests, Hibernate bootstrap, Flyway/PostgreSQL and SQL Server integration tests. This environment has Java 21 but no Maven or .NET SDK.
- Next: generate the remaining Foundgine Java persistence metadata and move CRM constraints/indexes/relationships into declarative YAML before removing any further host configuration. Then run both enterprise CI jobs against their real databases.


## H. Checkpoint 17: CRM infrastructure storage generation

- Added YAML storage declarations for Shipment, Invoice, Payment, OutboxMessage and AdminAuditEntry, including their composite keys, explicit columns, checks, indexes, foreign keys, lengths, precision, value-generation behaviour, SQL column type and default SQL.
- Extended `generate-persistence-model.py` to generate these five EF-only mappings in `CrmStorage.g.cs`, including descending indexes and the distinction between one-to-many and one-to-one foreign-key builder overloads.
- Removed `CrmEfOnlyStorage.cs`; `CrmEf.ConfigureModel` now applies the single generated CRM storage configuration.
- Updated persistence tests and documentation.
- Verification: `scripts/validate-all.py` passed; 15 persistence tests and 5 authorization tests passed; generated persistence, authorization and workflow artifacts are current.
- Not run: .NET build/tests, Maven/JDK 27 build/tests, SQL Server integration tests, Docker/E2E. Toolchains remain unavailable in this environment.
- Next: generate Java ERP entity property declarations without replacing JPA/application behaviour; then continue API DTO/validation generation, migration definitions and schema-drift verification.


## I. Checkpoint 18: Advanced Supply Chain semantic and authorization YAML

- Product v1/v2 YAML now declares required fields, the SKU alias and versioned pattern, Category capabilities/dimension, and SafetyStock capabilities/range. The C# and Java YAML semantic compilers materialize field aliases, capabilities and supported constraints into the semantic overlay.
- `ProductSemanticConfiguration.g.cs` is generated from the Product YAML dimension declarations; handwritten `ProductConfiguration.cs` retains persistence, identity mapping and multi-hop application traversals.
- Added `src/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml` for actor claim binding, role grants, tenant row filters, warehouse claim scopes, field exclusions/writes, relationship grants, capability evidence and client-claim validation. `SupplyChainAuthorizationConfiguration.g.cs` is generated from it for C#. Entity-local warehouse claim scopes were removed to avoid duplicate declarations. C# and Java include resolvers accept the authorization fragment; the Java host's authorization adapter remains fluent in this checkpoint.
- Added YAML include/compiler validation, Product semantic and authorization regression tests, generated artifact drift checks in the YAML pipeline, and updated sample documentation.
- Python verification: `python scripts/generate-supply-chain-semantic-config.py --check` passed; `python scripts/generate-supply-chain-authorization.py --check` passed; `python tools/check-advanced-yaml-sample.py` passed (18 model documents, 17 logical models, 17 tables); YAML parsing and include merge passed. `python tools/generate-repo-index.py` ran; it reports pre-existing missing REPO-MAP references to `standards/semantic-execution` and `assets`.
- Not run: .NET 10 build/tests (SDK unavailable). Generated C# and runtime tests still require the CI .NET toolchain.


## J. Checkpoint 19: Java Advanced authorization now YAML-generated

- Registered generated `SupplyChainAuthorizationConfiguration` from `SupplyChainFoundgineModel`; removed the duplicated fluent actor claims, claim scopes, read-only marker, role/entity grants, row filters, field exclusions/writes, relationship grants and named capability evidence. `src/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml` is now the source for both C# and Java adapters.
- Fixed Java role-name generation: YAML `WarehouseOperator` and `SupplyChainManager` become `WAREHOUSE_OPERATOR` and `SUPPLY_CHAIN_MANAGER`, matching Java `Authorization.Role` and trusted identity role names.
- Kept request-specific host narrowing (trusted tenant claim, intersection of host warehouse allow-list with validated client scope, read-only enforcement) in `SupplyChainAuthorization`; kept command-payload permissions in `CommandAuthorizationModel` because those types are not persisted domain entities.
- Added a regression test for YAML-generated role names and representative grants; updated Java Advanced sample docs and changelog.
- Pending verification: Maven/JDK 27 and .NET 10 builds/tests are unavailable in this environment. Python generator/validation checks are run for this checkpoint.
- This checkpoint's follow-on semantic migration is recorded in checkpoint 20 below.


## K. Checkpoint 20: Advanced Supply Chain semantic configuration is YAML-generated in both hosts

- Expanded all 17 shared model YAML definitions with the semantic properties needed for dimensions, weighted aliases and event timestamps. YAML now owns field naming, dimensions/dimension names, event markers, `Supplier`'s minimum alias weight, weighted field aliases (`State`, `TradingName`, `DueDate`, and `vendor`), and `ProductComponent.QuantityPerParent` with `Default | Writable` capabilities and a non-negative range constraint.
- Extended the shared JSON Schema and both runtime compilers to validate/materialize weighted field aliases, `Default` capability, `fieldNaming`, `minimumAliasWeight` and event timestamp declarations. The Java semantic compiler accepts host member type overrides so `InventoryMovement.OccurredAt` retains `OffsetDateTime` instead of being coerced to `Instant`.
- Replaced the Product-only generator with `scripts/generate-supply-chain-semantic-config.py`, generating `SupplyChainSemanticConfiguration.g.cs` and `SupplyChainSemanticConfiguration.java` from all 17 model contracts. C# and Java Advanced hosts now register these generated typed semantic declarations.
- Removed duplicate handwritten semantic configuration from C# entity configuration classes and deleted Java `SemanticConfigurations.java` and `ProductConfiguration.java`; persistence, identity maps and physical connections remain host-owned. Application-specific traversals remain explicit host configuration.
- Added/renamed Java regression tests for YAML-generated authorization and semantic metadata, including field alias weights and ProductComponent quantity constraints. Updated C# and Java sample documentation and the YAML v1 architecture reference.
- Verification run: `python3 tools/yaml-pipeline/validate_contract.py` passed (20 manifest fixtures; 17 valid, 3 invalid); `python3 tools/check-advanced-yaml-sample.py` passed (18 model documents, 17 logical models, 17 tables); semantic generation drift passed; authorization generation drift passed. `tools/doc-audit-links.py` checked 313 files and reported 19 missing local links in unrelated/pre-existing documentation paths.
- Not run: Maven/JDK 27 tests, .NET 10 build/tests, SQL/database integration. Environment has Java 21, no Maven and no .NET SDK.
- Java ERP persistence-field generation is completed in checkpoint 21. Next: generate API DTOs and validation metadata, then migration definitions and schema-drift verification; run both language CI suites when the toolchains are available.


## L. Checkpoint 21: Java ERP entity persistence fields generated from YAML

- Extended `generate-persistence-model.py` to emit one Java `*PersistenceFields` mapped-superclass base per ERP entity from `entities.yaml` and `persistence.yaml`. All 12 ERP entity classes now extend their generated base; handwritten scalar field declarations were removed while constructors, getters, domain methods and nested composite id classes remain in the entity classes.
- The three assigned-id entities (Shipment, Invoice, Payment) retain `AssignedIdEntity` through a YAML-declared `javaBaseClass` on their generated bases.
- Regenerated `META-INF/orm.xml`: field/id/column metadata is declared on the generated mapped superclasses; concrete entities retain table/schema and `id-class` declarations. Database-generated `updated_at` remains non-insertable for all three applicable entities.
- Added generator drift coverage and updated the persistence generation documentation.
- Verification: `python3 src/enterprise/scripts/validate-all.py` passed (16 persistence tests, 5 authorization tests, all YAML/contracts/vocabulary/workflow checks); persistence generator `--check` passed. A targeted `javac` compile of all 12 ERP entities and generated bases passed on Java 21 using minimal JPA/AssignedIdEntity stubs; this checks Java inheritance, field visibility, constructors and entity syntax, not real Hibernate/JPA bootstrap.
- Not run: Maven/JDK 27, real Spring/Hibernate ORM bootstrap, database integration, .NET 10.
- Next: generate API DTOs and validation metadata from YAML, then migration definitions and schema-drift verification.

## M. Checkpoint 22: API DTO and validation contracts generated from YAML

- Added `crm/definition/api.yaml` for CustomerRequest, ContactRequest, OpportunityRequest, QuoteLineRequest and QuoteRequest, preserving the nullable request shapes and capturing existing service constraints (email format/length, name/SKU lengths, enum values, positive quantities and non-negative prices/amounts).
- Added `erp/definition/api.yaml` for OrderRequest (including nested Line), CancelOrderRequest and CompleteReturnRequest, capturing required fields, schema version, max lengths and numeric constraints.
- Added `generate-api-contracts.py`, producing the CRM C# request records, ERP Java records in the packages already consumed by application services, a combined DTO JSON Schema and per-package ERP JSON Schemas.
- Replaced handwritten CRM request record declarations and ERP command record declarations with generated sources; application services and endpoint signatures continue to use the same names and namespaces/packages.
- Added drift and JSON Schema Draft 2020-12 meta-schema tests to the enterprise validation suite.
- Verification: `python3 src/enterprise/scripts/validate-all.py` passed (19 persistence/API tests, 3 API contract tests, 5 authorization tests plus YAML, persistence, semantic and workflow checks); generated ERP Java records compiled with javac 21.
- Not run: .NET 10 build/tests, full Maven/JDK 27 suite, API host integration tests, live HTTP JSON Schema enforcement. Generated schemas are metadata at this stage; existing service validators remain authoritative.
- Next: move database migration definitions into declarative YAML and generate migration artifacts, then implement schema drift verification.


## N. Next after checkpoint 22

1. Move CRM/ERP database migration definitions into YAML and generate deterministic provider migration artifacts. Preserve existing migration history and never rewrite already-applied migration identities.
2. Add migration parity checks against current EF Core/Flyway migration sources before switching any host to generated migrations.
3. Implement database schema drift verification from generated persistence + migration metadata (tables, columns, nullability, keys, indexes, constraints, foreign keys and provider types).
4. Expand API DTO coverage to remaining fulfilment commands, response projections and workflow boundaries; introduce JSON Schema enforcement only after host-level compatibility tests.
5. Run .NET 10 and Maven/JDK 27 suites plus SQL Server/PostgreSQL integration and E2E in CI.

## O. Checkpoint 23: migration inventory and schema drift foundation

- Added `database-migrations.yaml` cataloguing all existing migration streams without rewriting their SQL/C# sources: six CRM PostgreSQL SQL migrations, one CRM SQL Server EF Core migration, and six ERP PostgreSQL migrations. Original identifiers and source paths are retained.
- Added a generator that emits SHA-256 migration source fingerprints and a YAML-derived expected schema snapshot. The checked-in generated catalog makes edits to existing migration sources visible to CI drift checks; applied migrations remain append-only.
- Added an offline schema drift verifier for tables, columns, logical types, nullability, configured lengths/precision, primary keys, indexes, checks and foreign keys, plus unit tests for matches and representative drift.
- Important limitation: no live SQL Server/PostgreSQL introspection adapters are implemented yet. The verifier accepts a provider-exported JSON snapshot; database-backed CI is still required. Existing migration SQL remains authoritative until parity is demonstrated and hosts are explicitly switched.


## P. Checkpoint 24: live database schema introspection adapters

- Added `introspect-database.py` with read-only PostgreSQL (`psycopg`/`psycopg2`) and SQL Server (`pyodbc`) catalog adapters. Credentials are read only from environment variables.
- Added logical type normalization and normalized snapshot export for tables, columns, nullability, string lengths, decimal precision, ordered primary keys, indexes, check constraints and foreign keys.
- Strengthened `verify-schema-drift.py` to detect unexpected domains/tables/columns/indexes/checks/foreign keys and changed index key columns/uniqueness, not just missing objects.
- Added unit tests for type normalization and extra-object/index-definition drift. `scripts/validate-all.py` passes (25 persistence/API tests, 5 authorization tests, YAML, semantic, workflow and generated-artifact checks).
- Not run: live PostgreSQL or SQL Server introspection; this environment has no DB services and optional DB drivers are not installed. No database was mutated.
- Scope gaps discovered: migration inventory contains a separate CRM PostgreSQL stream, but the canonical persistence model currently declares CRM SQL Server and ERP PostgreSQL only. In addition, ERP migration-created inbox tables, storage-only columns (including outbox payload and creation timestamps), lengths/precision and constraints/indexes are not all represented in the current persistence YAML snapshot. The live verifier will correctly report these as drift; do not add a blocking CI gate until YAML declares them.
- Next: complete migration-to-persistence parity (including CRM PostgreSQL or formally identify that stream), then run both supported adapters against provisioned CI databases and resolve actual schema drift.


## Q. Checkpoint 25: Temporal integration is driven by cross-domain integration YAML

- Extended `crm/definition/integrations.yaml` and `erp/definition/integrations.yaml` with Temporal workflow task queues, input contracts, deterministic workflow-ID templates, idempotency keys, the customer-to-cash Java child workflow, shipment/invoice/payment signal contracts, ERP event types, projection activity queue and parent workflow signal target.
- Corrected the CRM `customer-to-cash` integration workflow reference from `CustomerFulfilmentWorkflow` to the actual registered `CustomerToCashWorkflow`.
- Added `generate-temporal-integrations.py`, which validates Temporal workflow registrations, declared plan queues and inputs, child workflow references, workflow-ID tenant/idempotency placeholders, signal names and payload contracts, event type coverage, and parent signal compatibility.
- Generated `generated/temporal-integrations.v1.json`, C# `TemporalIntegrationNames.g.cs`, Java `TemporalIntegrationNames.java`, and ERP `ErpTemporalIntegrationNames.java`.
- Wired generated names, queues, workflow ID templates, event types and signal names into the CRM outbox starter, C# customer-to-cash worker, Java workflow annotations/worker, Java projection workflow and ERP transactional outbox relay. This removes duplicate hard-coded Temporal routing names from these integration paths.
- Added generator regression tests and integrated generation drift/tests into `scripts/validate-all.py`. Added Temporal integration YAML documentation.
- Verification: `python3 src/enterprise/scripts/validate-all.py` passed; 6 Temporal integration generator tests passed; generated Java constants and Temporal workflow interfaces compiled with Java 21 plus minimal Temporal annotation stubs. Full .NET 10, Maven/JDK 27, Temporal SDK/TestWorkflowEnvironment and service integration tests remain unrun in this environment.
- Remaining: apply the same YAML-derived registration to return-processing and other non-catalogued workflow entry points, then add full cross-language Temporal TestWorkflowEnvironment coverage for duplicate starts, outbox redelivery, signal routing and worker restart/replay.

## R. Model and stitching integration — checkpoint 26

- Made domain `relationships.yaml` the sole source for same-domain stitching joins. Generated CRM/ERP semantic vocabularies now carry `sourceField`, `targetField` and cardinality on each published relationship; joins to unreadable entities have their endpoint fields suppressed so orchestration cannot use hidden keys.
- Reduced `contracts/semantic/composition.v1.json` to orchestration-owned cross-domain correlations and concepts. Cross-domain correlation cardinality is declared in CRM `integrations.yaml` and checked against the composition. Concept fragments now refer to domain relationship names (`orders`, `shipments`, `invoices`) rather than copied link declarations.
- Added `WorkflowCompositionContract` in C# and Java to read cross-domain links and concept definitions. `VocabularyContract` now preserves join fields from each domain vocabulary. `WorkflowModel` compiles a concept definition into the same `ExecutionGraph` used by `StitchSession`.
- Replaced the manually duplicated CRM/ERP link declarations and hand-authored customer-fulfilment graph in both `OrderToCashWorkflowModel` implementations. The graph is now built from the generated `customer-order-fulfilment` concept plus the trusted CRM customer ID; local links derive from each domain model and the CRM-to-ERP link comes from the integration correlation.
- Updated the open-intent `ComposedVocabulary` to derive intra-domain links from vocabulary relationship metadata and use composition links only for cross-domain correlations. `LexicalGrounder` and `IntentComposer` therefore consume the same joined model as the fluent `WorkflowModel`/`StitchSession` path.
- Added regression coverage for relationship provenance, correlation cardinality, concept-to-graph topology and the shared five-read fulfilment stitch. Added semantic composition tests to `scripts/validate-all.py`.
- Verification: `python3 src/enterprise/scripts/validate-all.py` passed (25 persistence/API/migration tests, 5 authorization tests, 13 semantic composition/vocabulary tests, 33 workflow/Temporal generator tests including 6 Temporal integration cases); `scripts/workflow-conformance.sh --java` passed (89 cases, 0 failed; CRM workflow model drift clean; 43 evidence cases checked); Java 21 compiled the dependency-free workflow library and an end-to-end model-to-StitchSession smoke test passed (5 nodes, 18 model links, 1 result). The Java OrderToCash model factory compiled and produced the same five-node graph.
- Not run: Maven Temporal module tests, Jackson/Temporal SDK integration tests, C# build and tests (.NET SDK unavailable), full .NET 10/JDK 27 suites. The Java conformance runner is the real workflow-library runner, but the smoke test uses a scripted in-memory domain rather than Temporal TestWorkflowEnvironment.
- Next: add a generic multi-concept plan test that compares `LexicalGrounder`'s `OpenIntent.Plan` with the compiled `WorkflowModel` graph; then run C# and Java Temporal `TestWorkflowEnvironment` integration tests on CI, including empty fan-out, duplicate keys, authorization refusal, activity failure evidence and replay after a model deployment change.


## S. Open-intent plan to relationship-graph bridge — checkpoint 27

- Added `IntentPlanGraphCompiler` in the Temporal orchestration module. It converts the representable subset of inbound/grounded `OpenIntent.Plan` into the same `ExecutionGraph` consumed by `StitchSession`, using `WorkflowModel`'s generated domain relationships and cross-domain composition links.
- Supported shape: exactly one root, one parent per child, and child `$map` bindings whose source fragment and field exactly match a published relationship join. Root `$in` values are resolved from plan input; selected fields, literal scalar/list filters and take limits are retained.
- The compiler returns an explicit unsupported reason for `$single`, scalar/first-row fragment bindings, non-relationship fan-out, ambiguous links and other structured bindings. These plans continue through `IntentStitcher`; no binding semantics are silently rewritten. This is a compatibility bridge, not full executor unification.
- Added regression tests for successful cross-domain graph compilation, `$single` fallback and mismatched join-field rejection.
- Checkpoint 28 added a parity test built from actual `IntentComposer` and `LexicalGrounder` outputs. The inbound relationship-backed plan is compiled into a graph and compared with the generated semantic concept graph for shared domain/entity topology, relationship names, selected join fields and trusted subject filter. The grounded five-fragment plan is compared directly with the concept graph; `$single`/`$first` remain explicitly unsupported by the bridge and retain the existing executor path.
- Verification: `python3 src/enterprise/scripts/validate-all.py` passed (25 persistence/API/migration, 5 authorization, 13 semantic and 33 workflow/Temporal generator tests). Java workflow conformance and the JUnit suite were not rerun for checkpoint 28; Maven/JUnit and Temporal SDK/TestWorkflowEnvironment are unavailable in this environment. C#/.NET 10 builds and tests are also unavailable.
- Next: add executor parity tests for skip-empty fan-out, duplicate keys, per-domain authorization and evidence/replay behaviour before routing eligible plans through `StitchSession`. Keep `$single`, `$first` and general data-only bindings on the existing executor until an equivalent cardinality/binding contract exists in the graph engine.


## S. Checkpoint 29: graph executor behavioural guardrails

- Added focused Java regression tests around the shared `StitchSession` executor for all-null parent join keys (skip the child read and complete with an empty relationship), duplicate numeric parent keys (deduplicate while preserving first-seen order), and failed/denied reads (terminal failure evidence containing only the error type).
- These cases complement the existing workflow conformance fixtures for no-root-row/empty fan-out, null-key skipping, 50-key caps, cross-representation numeric key matching, denied root/child reads, refusal to answer a failed read, and hash-chain integrity.
- Verification: `python3 src/enterprise/scripts/validate-all.py` passed (25 persistence/migration, 3 API contract, 5 authorization, 13 semantic, and 33 workflow/Temporal generator tests). `scripts/workflow-conformance.sh --java` passed (89 cases, 0 failed; 43 evidence cases, 0 failed).
- Not run: Maven/JUnit and Temporal SDK tests, .NET 10 build/tests, or live Temporal replay/TestWorkflowEnvironment; the Java SDK build toolchain is unavailable.
- Next: add the same failure-evidence hook to the YAML workflow-plan interpreter, then exercise the graph and YAML paths under the real Temporal test environment. Keep per-domain authorization enforced by each domain activity; graph compilation must never become an authorization bypass.

## S. Checkpoint 30: Temporal semantic subworkflow dispatch

- Added a durable `SemanticIntentWorkflow` parent in C# and Java. It accepts only a compiled, metadata-pinned `WorkflowIntentComposer.Plan`, executes dependency-ready steps as Temporal child workflows in parallel waves, and rejects invalid or stalled dependency graphs.
- Added a generic `FoundgineDomainSubworkflowWorkflow` child registered on each domain task queue. It invokes the domain-owned `foundgine.subworkflow.execute` activity with the selected subworkflow name/version and the pinned metadata fingerprint.
- Added trusted domain task-queue routing and a mandatory opaque host-created security-context reference. Every domain activity crosses an authorization interface immediately before execution; the caller's natural-language intent cannot supply task queues or authorization claims.
- Added typed Evidence forwarding: only the exact declared Evidence name/version can cross a dependency edge; missing, ambiguous, undeclared or mismatched Evidence fails closed. Arbitrary prior activity results are not forwarded.
- Added activity-envelope validation against the pinned domain, metadata version/fingerprint, selected subworkflow and optional Service; added domain worker registration helpers in both languages.
- Added C# Temporal integration regression coverage and Java Temporal test-server regression coverage for CRM-to-ERP child dispatch and typed Evidence propagation.
- Added `src/enterprise/docs/semantic-subworkflow-temporal-dispatch.md` documenting worker topology, trusted routing, authorization, Evidence isolation, replay, drift and host registration.
- Verification limitation: this environment has no .NET SDK or Maven/Temporal SDK cache, so the new SDK-backed C# and Java tests could not be executed here. Java 21 and Python validation remain available; report those separately and do not treat source-only inspection as a successful SDK build.
- Important remaining integration: each domain host must implement its own executor that binds the metadata-pinned subworkflow version to the domain's generated executable workflow and returns an envelope from the same metadata snapshot. The generic adapter intentionally does not invent domain business handlers.

## T. Item 15 follow-up: compiled workflow steps bound to the Foundgine runtime (checkpoint item15-wip21)

- Done in both languages: `Foundgine.Workflow.Runtime` (C#) and `foundgine-workflow-runtime` (Java) execute compiled YAML workflow steps as `ReadIntent`s through `IFoundgineExecutor` (see `src/platform/COMPILED-SEMANTIC-WORKFLOW-EXECUTION.md`, "Foundgine runtime binding").
- Verified offline: C# 9/9 (scratch project, real Core/Runtime/Workflow sources, warnings as errors, YamlDotNet files left out); Java 8/8 new tests and the existing `CompiledSemanticWorkflowTest` (`javac` from the JRE's `jdk.compiler` module; Jackson-dependent YAML/recovery/IR-JSON files left out, test-only Jackson and JUnit stand-ins). Not run: `mvn -pl foundgine-workflow-runtime test` and `dotnet test` with real packages; run both when Maven Central / nuget.org are reachable.
- Open: only `read/query` steps have a runtime binding; `search`, `aggregate` and mutation steps are rejected until their semantic operations are mapped.
- Open: wire the binding into the domain workers (CRM .NET, ERP Java) and the Temporal domain activity, with each host's real security-context resolver (warrant-backed) and versioned runtime catalogue.
- Open: Java `IFoundgineWorkflowSecurityContextResolver` parity is synchronous (the Java operation port is synchronous); revisit if the Java port becomes async.

## Item 23 wip35: Java compile fix

- `InProcessFoundgineWorkflowEngine` (foundgine-extensions, Temporal hosting) used `List` in `Run.discoverDomainMetadata` without `import java.util.List;`. Added the import.
- Swept all 1,749 Java sources under `src/java` and `src/enterprise` with `javac -proc:none` for unresolved JDK types. No other missing JDK imports. The remaining unresolved symbols are Maven dependencies (Spring, Jakarta Persistence, Temporal, Jackson) that are unavailable offline. A real `mvn -q compile` on the user's machine is still the authoritative check.

## Item 23 wip36: enterprise local NuGet feed

- `src/enterprise/scripts/pack-foundgine.sh` packed `src/csharp/Foundgine.Extensions/Foundgine.Extensions.csproj`, which does not exist. The `Foundgine.Extensions` package comes from `Foundgine.Extensions.Package`, so the script stopped with "Project not found", `nuget-local` stayed empty, and Crm.Api could not restore. That made every package namespace in Crm.Api unresolved, including `Temporalio.Extensions.OpenTelemetry`. Fixed the project list.
- Added `scripts/pack-foundgine.ps1` for Windows. It packs the same five packages, checks each `.nupkg`, and clears stale 3.4.7 copies from the user's NuGet cache.
- Crm.Api: raised the `Temporalio.Extensions.OpenTelemetry` floor from 1.7.0 to 1.21.1 to match `Temporalio` (NuGet resolves the lowest version in a range).
- Not run here (no .NET SDK or nuget.org): `dotnet pack` and `dotnet build crm/Crm.slnx`.

## Declarative platform, Phase 1 slice 1: YAML platform extension (Python reference)

- Everything stays `schemaVersion: 1`; there is no v2 or v3. The schema gains optional model `type`/`ownership`, property `references`, platform services (persistence, owns, events, subscriptions, composition, cache), per-column `name`/`valueGeneration`, `identity`, `concurrency`. Existing v1 fixtures, the three sample configurations and the existing preflight are unchanged and pass.
- The platform rules switch on when a document declares a platform service (a `services[]` entry without `kind`) or any model `ownership`; then every model needs `type` and `ownership`.
- `yaml_contract.py`: `platform_errors` (ownership, one asset and DbContext per service, topic names, subscriptions, composition, composite cycles, cache keys, storage facts against properties). Errors are `[code] $.path: message`.
- Shared corpus `src/conformance/configuration/platform/` (1 valid plan-section-7 proof of concept, 24 invalid) with its own manifest; `validate_contract.py` fails unless each invalid fixture reports its exact code. Verified with Python only; a broken fixture was shown to fail the gate.
- NOT done: C# and Java compilers do not know the new constructs, the 17-model Supply Chain migration, source-file locations in errors. Open design questions are in `docs/architecture/yaml-configuration-platform.md` (cross-service foreign keys first).
- Not run: the C# and Java configuration test suites (no SDKs here). They embed `src/conformance/configuration/**` as content but read named files, so `platform/` should not affect them.

## Item 23 wip41: composite keys as identity surrogate + unique index (in progress)

- Java core only so far. `FoundginePersistenceBuilder.hasKey(a, b, ...)` (two or more members) declares a composite key, typically the foreign keys of a stitching model.
- `FoundgineModelCompiler` lowers it for mapped and storage-only types:
  - The primary key becomes an identity surrogate: the `hasKey(x::id)` member, or by convention the mapped `id` member.
  - That column is required and `GENERATED BY DEFAULT AS IDENTITY` unless the property already declares identity.
  - A unique index `ux_<table>_<cols>` is added over the composite members unless an equal unique index is already declared.
  - Errors are reported for a missing surrogate, a surrogate inside the composite, a non-integral surrogate, or a surrogate with a default.
- `foundgine-migrations` needs no change; it already emits identity columns and unique indexes from metadata.
- NOT compiled or tested yet. An offline `javac` attempt stopped on incomplete Jackson stand-ins in untouched files.
- Next steps:
  - Java: compile and add tests.
  - C#: parity (`HasKey(x => new {...})`, `HasUniqueIndex`, `ColumnMetadata.IsIdentity`, `IndexMetadata`, `EntityMetadata.Indexes`, strict mode).
  - YAML: lower `db.key: [A, B]` in the C# and Java YAML compilers.
  - Samples: give `ProductComponent` an `Id` identity column and drop the `hasKey(ParentProductId)` workaround.
  - ERP: optional Flyway V7 for the composite-key tables.

- Federation sync runtime port (branch wip-sync-tenancy), C# and Java ports of `src/federation/python/foundgine_federation_sync`:
  C# (`src/federation/csharp/Foundgine.Federation.Sync`): tenancy, envelope, plan, values, transport, owner store, outbox relay, migrator, seeder, projection consumer and the `Federation`/`FederationCommands` wiring are written but NEVER COMPILED (no .NET SDK in the last session; the foundation files up to `Transport.cs` did build). Java (`src/federation/java/src/main/java/com/foundgine/federation/sync`): the same set is written and COMPILES with `jdk.compiler` (no Maven here); verified by a smoke run (tenant rules, envelope round trip, canonical values, CRC-32 partitions equal to Python zlib) and by driving the owner store through a recording fake JDBC connection (SQL text and placeholder order; no real PostgreSQL). `SyncFoundationTest` (JUnit) was written but not run. Not done in either language: the Npgsql / JDBC connection and Kafka adapters, a runnable CLI/worker, and an end-to-end run against Postgres + Kafka. Security-test verifier error (PostgresAuthorizationSecurityUnitOfWorkTests, PostgresTransferFundsAuthorizationEvidenceTests have no result): still needs `security-penetration-1.trx` from the failing run; do not add them to `security-test-exemptions.txt`.

## Checkpoint 27 (3.4.8 preparation)

- C# `FoundgineYamlPlatformValidator` added. With .NET SDK 10 and YamlDotNet 16.3.0 built from source: Federation CLI builds (0 warnings), CRM and Support domains start, federation conformance scenarios pass, 36/36 platform fixtures pass, `Foundgine.Configuration.Tests` 100/100 on the offline xunit shim.
- Still to run: `src/federation/e2e-temporal.sh` (needs Temporalio from nuget.org, Maven and Docker), `dotnet test` with real xunit.
- Security verifier: cause still unknown for the two unrun Postgres test files. The verifier now prints diagnostics; get the output, or `security-penetration-1.trx`, from the next run.
- `enterprise-ci.yml` still pins `FOUNDGINE_REF: v3.4.7` and `FOUNDGINE_VERSION: 3.4.7`; move both after tag `v3.4.8` exists.
