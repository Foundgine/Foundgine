# Outstanding work (checkpoint 24)

Compiled from IMPLEMENTATION-PLAN-yaml-v1-core.md (sections 6-8), the sessions so far and this
checkpoint's own state. The current sandbox has Java 21 but no Maven, no JDK 27 and no .NET SDK;
network access is unavailable. SDK-dependent verification remains pending.

Next platform track (Phase 1 slice 1 done in the Python reference; Java compiler written but uncompiled (needs `mvn test`, see CHANGELOG); C# compiler and sample migration open, see `docs/architecture/yaml-configuration-platform.md`): `IMPLEMENTATION-PLAN-declarative-model-platform.md` (YAML v3, canonical IR,
generated entities + EF Core configurations/DbContext/migrations, outbox/inbox, Kafka sync, composite projections, Redis).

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