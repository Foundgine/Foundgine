# Enterprise platform implementation plan

Status: **IN PROGRESS — baseline audit of the supplied `Foundgine.zip`** (2026-12-13).

This is the acceptance plan for the 17-area enterprise-platform scope. It supplements the YAML v1 and declarative-model plans; it does not replace their contracts or authorize a second runtime. YAML remains the source of declarative domain definitions, the existing Foundgine semantic/authorization/execution boundaries remain authoritative, and C# and Java must satisfy the same externally observable contract.

## 1. Delivery invariants

1. YAML is authoritative for declarative domain, integration, persistence, workflow, stitching, projection and sync definitions. Handwritten host code is limited to executable business behavior and infrastructure bindings that cannot safely be declared.
2. C# and Java consume the same normalized contract and canonical IR. Shared fixtures and conformance vectors must prove equivalent diagnostics, fingerprints, generated declarations and runtime outcomes.
3. Generation is deterministic and reproducible. A normal build checks freshness and fails on drift; it does not silently rewrite committed outputs.
4. Generated artifacts are source outputs, not competing runtime registries. Runtime authorization, tenant identity and provider boundaries remain host-controlled and fail closed.
5. Do not remove handwritten implementations until generated replacements compile and pass behavioral parity tests, including replay where applicable.
6. Do not mark code as compiled, tests as passed, providers as production-ready, or infrastructure as verified unless the relevant command or live integration was run.
7. Avoid generated JSON unless it is a versioned, language-neutral contract/IR, manifest, fixture, or other explicitly consumed artifact. Do not create JSON copies of data already represented by YAML without a demonstrated consumer.

## 2. Supplied archive baseline and verification environment

- Input: `Foundgine.zip`, extracted for inspection. The archive contains no `.git` directory, so branch, commit and Git history cannot be established from it.
- Repository version declarations: root changelog and Java Maven parent identify 3.4.8.
- Available here: Python 3.13.5, Java 21, Node 22.16.0.
- Unavailable here: .NET SDK, Maven, JDK 27 and Docker. Live Kafka/Connect, Redis, PostgreSQL and SQL Server infrastructure is not available for verification.
- `src/enterprise` is empty in this archive. The existing federation sample under `codegen/samples/Customer360` contains CRM, Finance and Support domains; it is not a substitute for the requested standalone CRM and ERP implementations.

### Baseline checks actually run

The command-level record and explicit non-runs are in [`docs/implementation/VERIFICATION-2026-12-13.md`](docs/implementation/VERIFICATION-2026-12-13.md).

| Check | Result |
|---|---|
| `python codegen/generate.py --check` | Passed; catalogs current, 34 sync outputs current |
| `python -m unittest discover -s src/csharp/Foundgine.Aot/python/tests -v` | 5 passed |
| `python -m unittest discover -s src/federation/tools/tests -v` | 9 passed |
| `sh src/platform/run.sh --compile-only` | Passed; Product Catalog and Supply Chain artifacts compiled |
| Platform Python test modules run separately | 113 tests; all module runs passed, 2 enterprise fixture tests skipped |
| Java workflow module main sources (`javac --release 21`) | Passed |
| Java federation sync + workflow JSON/YAML main sources (`javac --release 21`) | Passed |
| `python tools/generate-repo-index.py --check` after plan and documentation updates | Passed |
| `python tools/doc-audit-links.py` after local-link corrections | Passed; 314 Markdown/text files and HTML local references checked |

The monolithic platform test command exceeded the execution window; the modules were then run separately. The two skipped platform tests explicitly report that enterprise CRM/ERP source fixtures are absent. No .NET build, Maven reactor, JDK 27 build, Temporal SDK test, Docker test, live database test, Kafka Connect test or Redis integration test has been run in this environment.

## 3. Workstream status and acceptance gates

Status labels: **PARTIAL** = useful implementation exists, but scope or verification is incomplete; **OPEN** = required implementation is absent or materially incomplete; **BLOCKED** = source work may proceed, but the required verification cannot be completed with the current toolchain/infrastructure.

| # | Area | Baseline status | Required completion and acceptance gate |
|---:|---|---|---|
| 1 | YAML platform | PARTIAL | Complete and version the YAML v1/v3 plans and schemas; define one canonical IR; validate references, ownership, cycles, constraints and diagnostics; prove byte-identical C#/Java IR and shared fixture outcomes. Current `src/platform` schemas are v1 and its compiler is Python. Existing C#/Java runtime YAML compilers are not yet evidence of full platform compiler parity. |
| 2 | Code generation | PARTIAL | Make `Foundgine.Aot` the single reusable generation engine; remove duplicate/obsolete generators; keep language-specific renderers thin; build-triggered generation/checking must be deterministic and fail on stale outputs. The Python engine exists under `src/csharp/Foundgine.Aot/python`; the obsolete `federation_codegen.py` is absent and the federation catalog/sync checks pass. The generic engine is not yet a compiled .NET AOT library/CLI. |
| 3 | C# compiler | PARTIAL | Complete the YAML-to-canonical-IR compiler, structured diagnostics, generation hooks, build integration, sample migrations and runtime binding. Existing Roslyn source generators and runtime YAML configuration compilers cover only parts of this scope. .NET compilation and tests remain blocked here. |
| 4 | Java compiler | PARTIAL | Complete the equivalent YAML-to-canonical-IR compiler, annotation-processing/generation hooks, build integration and sample migration; compare diagnostics and outputs with C#. Java source exists, but the Maven reactor targets JDK 27 and Maven/JDK 27 are unavailable here. |
| 5 | Generated workspace | PARTIAL | Generate a ready-to-open workspace containing the solution, Maven aggregator, all intended samples, project references, infrastructure, YAML definitions, local secrets templates and run/test instructions. Existing root C# solution, Maven aggregator and templates are not yet proof that one generated workspace is complete and runnable. |
| 6 | Enterprise CRM and ERP | OPEN | Restore/add the actual CRM and ERP YAML-only definitions, generated implementations, persistence mappings, migrations, APIs and integration tests. `src/enterprise` is empty in this archive; the federation CRM/Finance/Support demo does not meet this requirement. |
| 7 | Temporal | PARTIAL / BLOCKED | Finish native workflow plans and matching C#/Java adapters, hooks, retries/timeouts, cancellation, failure evidence, compensation, determinism and replay. Keep handwritten workflows until parity is proven. SDK-backed Temporal compilation and replay tests are not verified here. |
| 8 | Stitching | PARTIAL | Complete evidence, cardinality, bounded fan-out, transformations, cancellation/timeouts, tracing, failure handling and cross-language parity. Existing graph and reference executors cover useful subsets; the unsupported plan shapes and full Temporal integration still need gates. |
| 9 | Business projections | OPEN | Add explicit invoice/payment facts and joins; calculate outstanding and overdue amounts from payment allocations using a deterministic as-of snapshot. Current Finance YAML has Invoice but no Payment model; its outstanding/overdue capabilities filter `Status: open` and sum invoice `Amount`, so they do not account for partial payments. |
| 10 | Kafka and CDC | PARTIAL | Add production Kafka producer/consumer providers in C# and Java; validate Debezium connector contracts; complete reconciliation, snapshot/incremental handoff, origin filtering, idempotency and failure recovery. Current code has transport ports, in-memory transports, relays/consumers, generated connector JSON and local Compose wiring, but no concrete Kafka client adapter was found in the inspected federation modules. |
| 11 | Persistence | PARTIAL | Complete YAML-driven EF Core/JPA entities and mappings, migrations, outbox/inbox and composite projections; prove migration-to-model parity against real PostgreSQL and SQL Server. Existing EF/JPA providers and generated sync DDL are foundations, not proof of complete generated enterprise persistence. |
| 12 | Redis | OPEN / NOT VERIFIED | Implement and test cache synchronization, invalidation, generation/fencing and distributed consistency through provider-neutral contracts, with Redis as an adapter rather than the source of truth. No complete Redis enterprise sync implementation was established by the supplied archive audit. |
| 13 | Security | PARTIAL | Preserve authorization-after-semantic-resolution, host-owned tenant identity, per-domain authorization, fail-closed behavior, no authority from retrieval/model output, origin validation and side-channel protections. Existing federation tenant/claim checks and workflow authorization boundaries are present; full security regression and provider integration gates remain. |
| 14 | CI/CD | PARTIAL | Add complete C#/Java/platform/conformance/security/generated-file/reproducibility gates, plus integration jobs for databases, Kafka/CDC, Redis and Temporal. Existing workflows cover several modules, but unavailable local toolchains mean this archive cannot establish green CI results. |
| 15 | Documentation | PARTIAL | Reconcile architecture, YAML v1/v3 contracts, code generation, workspace setup, enterprise examples, Temporal, stitching, projections, sync, security and operational runbooks with actual generated behavior. Current docs contain conflicting/stale status descriptions. |
| 16 | Repository cleanup | OPEN | Remove obsolete/duplicate files, stale scripts, unnecessary generated JSON and empty or misleading directories only after references and build consumers are checked. The empty `src/enterprise` tree is documented as absent, stale checkpoint notes have been moved to a dated archive, broken local documentation links have been corrected, and interpreter caches have been removed. Further source deletion remains gated on reference/build-consumer checks. |
| 17 | Release readiness | OPEN / BLOCKED | Align versions, regenerate outputs, prove clean builds, package NuGet/Maven artifacts and complete the release checklist. The archive declares 3.4.8 but no release build/package verification was possible here. |

## 4. Implementation sequence

### Phase A — Contract and source-of-truth reconciliation

- Reconcile `IMPLEMENTATION-PLAN-declarative-model-platform.md`, `IMPLEMENTATION-PLAN-yaml-v1-core.md`, `OUTSTANDING-WORK.md`, `src/platform/STATUS.md`, changelog and current source tree.
- Establish the authoritative v1 and v3 schema/IR compatibility policy and shared conformance fixtures.
- Restore or explicitly relocate the missing CRM/ERP source-of-truth files before generating enterprise code.
- Define the canonical Payment/allocation model and as-of balance semantics before changing the Finance execution path.

**Exit:** one accurate implementation matrix; no stale claims about missing enterprise files or unrun builds; versioned schema/IR contracts and golden fixtures approved by both language ports.

### Phase B — Compiler and generator foundation

- Complete the shared `Foundgine.Aot` engine and the C#/Java YAML compilers.
- Integrate generation into normal C# and Maven build lifecycles with `--check` behavior in CI.
- Generate the complete workspace from YAML and verify clean regeneration.

**Exit:** C# and Java compile the same fixture set, produce equivalent canonical IR and generated contracts, and a clean workspace opens/builds without manual project repair.

### Phase C — Enterprise domain and persistence generation

- Add CRM and ERP YAML definitions for models, semantic capabilities, authorization, storage, relationships, migrations, services and integrations.
- Generate C# EF Core and Java JPA entities/mappings, API contracts, migrations and registrations.
- Complete outbox/inbox and composite projection persistence.

**Exit:** both hosts start from generated declarations; PostgreSQL and SQL Server schema checks pass; no hand-maintained duplicate model/persistence declarations remain.

### Phase D — Temporal and stitching execution

- Generate native workflow plans and bind them to the existing C#/Java workflow runtimes and Temporal adapters.
- Complete cardinality, bounded fan-out, transformations, failure evidence, retry/timeout/cancellation and replay semantics.
- Keep host authorization at every domain boundary.

**Exit:** shared workflow/stitching vectors pass in both languages; real Temporal test environments pass replay and failure scenarios; handwritten workflows are removed only after parity.

### Phase E — Business projections and distributed synchronization

- Implement invoice/payment joins and deterministic outstanding/overdue projections from payment facts.
- Implement concrete Kafka providers, Debezium CDC, origin filtering, snapshot/incremental reconciliation and idempotent recovery.
- Complete Redis-backed cache/invalidation synchronization using provider-neutral consistency contracts.

**Exit:** C#/Java projection and event behavior is equivalent; replay/reconciliation tests pass; live Kafka Connect, Redis and database integration tests pass.

### Phase F — Security, CI, docs and release

- Complete tenant isolation, authorization, failure, side-channel and provider-boundary regression suites.
- Make CI enforce every contract, generated-file freshness, both language builds, integration tests and security gates.
- Reconcile documentation, remove only proven-obsolete files, align versions and create reproducible release packages.

**Exit:** all mandatory CI jobs green; package restore/build/test from a clean checkout; complete generated workspace and release archive; remaining external blockers explicitly listed.

## 5. Required final delivery contents

1. Complete updated repository ZIP and complete generated workspace.
2. This implementation plan updated with actual status and evidence.
3. Changelog entries for implemented behavior and migrations.
4. Machine-generated inventory of added, changed, deleted, migrated and generated files.
5. C# and Java build logs with exact SDK/JDK versions and commands.
6. Unit, integration, security and cross-language conformance results.
7. CI workflow run links/results where available.
8. Explicit blockers for unavailable SDKs, dependencies, credentials or infrastructure. A blocked check must remain blocked, never be converted to a pass by source inspection.
