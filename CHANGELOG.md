# Changelog

## Unreleased

- **Behavior change (Customer360 federation):** a customer a domain does not recognise is no longer reported as "without" something, or counted as 0. The outcome has a `coverage` section (asked, recognised and unrecognised per domain), and the stored `OpenTickets` is null until Support knows the customer. "Without open tickets", "no open tickets" and "neither invoices nor tickets" no longer list such a customer. Commerce now has a customer register too (`commerce.accounts`). On an existing database that table starts empty, so Commerce reports every customer as unknown until it is filled.
- Customer360 workflows declare how fresh a read of the stored CustomerHealth must be (`consistency`: `cached` or `verified`, default `verified`). A caller can require `verified` but cannot loosen it.
- Fix (Python sync runtime): a row deleted and then created again under the same key restarted at version 1, so the projection dropped it or kept the old row. It now continues above the delete, as in C# and Java. To repair a projection already affected, clear it and take fresh snapshots.

- **Security fix (C# and Java), behavior change:** with fluent or YAML-generated authorization, granting any one of create, update or delete on an entity allowed all three. Each kind of change now needs its own grant, and an upsert needs both create and update. Grant every kind a role relies on. A custom `ISemanticAuthorizationPolicy` that wraps another must forward the new `CanMutateEntity` method, or the wrapped policy's per-kind rules are skipped.
- Supply Chain Simple YAML samples: prices come from the product, order totals follow the order lines, and only a Pending order can be changed.

- **Security fix (C# and Java):** calling `where` more than once on a mutation in `SemanticMutationIntentBuilder` replaced the earlier condition, so an update or delete could affect more rows than intended. Conditions are now combined with AND.

- New Supply Chain Simple YAML samples (`Foundgine.SupplyChain.Simple.Yaml`, `foundgine-supply-chain-simple-yaml`): one YAML definition generates both, with open-intent reads and writes.

- The Advanced Supply Chain sample (C# and Java), with its tests, is now also in the Advanced YAML sample folders. The original samples are kept.

- The C# and Java `Advanced.Yaml` samples now also carry the full Advanced Supply Chain sample and its tests, under their own namespaces and artifact names. The Advanced samples are unchanged.

# Foundgine 3.5.1

**Release date:** January 1, 2027

**Important:** This release includes breaking changes and new functionality despite its patch version. Several changes affect SQL execution, authorization, pagination and mutation behavior. Review the breaking changes and upgrade notes before upgrading.

## Federation

### Record discovery and listing

- Requests that identify a single record type, such as "find invoices" or "find tickets", now return matching records.
- Domains can expose record listings through the `kind: records` capability, explicitly declaring returned fields and required claims.
- Customer360 now exposes dedicated listing capabilities for invoices, tickets and orders.
- Requests such as "find orders", "find purchases", "find customer orders" and "find billing accounts" now return the requested records rather than customers.
- Requests such as "customer tickets" and "customer invoices" now list the corresponding records.
- Record listings support pagination, with a default page size of 100 and a maximum of 1,000 records.
- Listing responses include `nextCursor` for retrieving subsequent pages.
- The Federation CLI supports `--limit` and `--cursor`.
- Listing measures can declare `requiredClaims`. Fields requiring unavailable claims are omitted from the response.

### Published values and counts

- "Customer <value>" and "customer name and <value>" run a value the subject's domain publishes for every customer, subject to its required claims.
- "Count invoices per customer" (also orders, tickets, payments and billing accounts) returns each customer's count, zero included.
- The C# per-customer summary no longer lists a count twice when the workflow already outputs it.

### Request interpretation and grounding

- Requests involving another record type and a condition, such as "orders with returns", now request clarification instead of silently returning customers.
- Requests joined exclusively by `or` now return customers matching either condition.
- Requests mixing `and` and `or` require clarification.
- Durable Temporal submission returns `UNSUPPORTED` for `or` expressions.
- Misspelled and abbreviated record names now produce suggestions without executing a request.
- Requests such as "customer records", "details of customers" and repeated record nouns are handled correctly.
- Conditions that cannot be matched safely to a capability are no longer silently discarded.
- Partial or ambiguous subject phrases now request clarification.
- Unsupported phrases, including "purchase orders" where no matching capability exists, are rejected.
- Subject extraction now preserves following conditions, including phrases such as "customers at risk".
- Requests such as "customers with failed payments" are refused rather than returning unrelated payment records.
- Customer360 record capabilities without predicates now match only their own record names.
- Ordering customers by a published value, counting them per value, or deriving a figure from it returns `DENIED` to a caller who may not read the value, and `UNSUPPORTED` otherwise.
- A request that claims a role in its wording ("as a dev-tenant analyst", "as an admin") is now `DENIED`.

## Export approval and authorization

### Explicit export operations

- Exports are now separate engine operations implemented through `IFoundgineExportExecutor`.
- Export operations require an explicit `<Entity>.Export` capability.
- Warrant-backed export requests additionally require an `export` grant.
- Export permissions are checked during authorization and again during execution.
- Requests containing any unauthorized operation are refused as a whole.
- Only authorization policies implementing `IExplicitNamedOperationPolicy` can authorize exports.
- The fluent authorization policy supports explicit export authorization. Custom policies must explicitly opt in.

### Export approval management

Added `FoundgineGatewayExportApprovalService`, providing:

- Independent export approval.
- Approval expiry.
- Approval revocation.
- Single-use approvals.
- Export approval evidence records.
- In-memory development storage.
- PostgreSQL-backed persistent storage.

PostgreSQL deployments use migration `005_gateway_export_approvals` and require a host-provided export plan codec.

Approval evidence now supports optional export ID and requester fields.

## SQL security and execution integrity

### Query execution limits

- SQL providers now enforce a maximum result size of 10,000 rows, regardless of pagination.
- Results exceeding the configured maximum are refused rather than silently truncated.
- C# hosts can configure the limit using the `maxRows` constructor argument.
- Java hosts can configure the limit using `withMaxRows`.
- The limit controls how many rows are read into memory, not the amount of work performed by the database.

### Pagination and relationship queries

- Queries involving child relationships that can multiply rows now apply filtering, sorting and pagination to root entities before joining child records.
- Pagination limits now apply to root entities rather than joined rows.
- Pages can consequently contain more result rows than their root page limit.
- Queries involving row-multiplying child relationships cannot sort by related fields when using limits or offsets.
- Root fields and root aggregates remain supported for sorting.
- Join multiplication is determined by whether the join uses the child's primary key rather than declared relationship cardinality.
- PostgreSQL offset queries without an explicit limit now use a valid maximum-limit representation.
- SQL access inspectors support the corresponding PostgreSQL and SQLite query forms.

### Cursor authorization

- SQL access gates can authorize the additional sort values and primary keys required to construct pagination cursors.
- Cursor output is disabled by default and must be explicitly enabled through `StorageEntity.CursorOutputs` in C# or `cursorOutputs` in Java.
- Cursor values are encoded, not encrypted, and may expose sortable values that are not otherwise selectable.
- Related aggregates returned for cursor construction must match the authorized sort definition.
- Requests supplying an existing cursor remain subject to the existing restrictions.
- SQL plan approvals now include page size and cursor column information.

### SQL plan integrity

- SQL read and mutation executors now require plans produced by the Foundgine SQL compiler.
- Manually constructed SQL plans are refused.
- Modified compiled plans are refused.
- Read plans require a compiler-produced execution manifest.
- SQL read and mutation plans are protected by compiler-generated integrity seals.
- Collection and array parameter values are included by content in plan integrity checks.
- SQL security conformance reports:
  - `sql.plan.not-compiled` for plans not produced by Foundgine.
  - `sql.plan.altered` for modified plans.

These integrity checks establish plan provenance and structural consistency. They are not cryptographic signatures and do not prove that arbitrary SQL text implements every declared authorization rule.

### Execution manifests and authorization provenance

- Added provider-neutral `ExecutionManifest` support in C# and Java.
- Manifests describe the fields an authorized execution may return, read and traverse.
- SQL providers verify manifest fingerprints against the authorized Execution IR.
- SQL projection bindings cannot exceed the authorized manifest.
- Manifest fingerprints are included in SQL plan integrity seals.
- SQL dispatch refuses plans without a valid manifest.
- Authorization provenance is bound to the exact provider plan and Execution IR before issuing security certificates.
- SQL authorization conformance now requires compiled authorization predicates to structurally match those attached to the authorized Execution IR.
- Missing, additional, modified and duplicate-node predicates are rejected.
- Related-row authorization rules are recorded in `SemanticQueryOptions.RelatedAuthorization`.
- SQL providers enforce these rules for rows read only for filtering, ordering and aggregate evaluation.

### SQL cache isolation

- SQL cache-context validation now rejects context bindings containing values or unused in SQL.
- Authorization context members without corresponding bindings are rejected.
- Provider-plan cache keys now include page size, offset and cursor.
- Java cached provider plans compare authorization bindings by value rather than object reference.

## Mutation security

- SQL providers validate create, upsert and update values against entity write rules before executing statements.
- Callers cannot create rows for another tenant or move existing rows into another tenant.
- C# update, delete and upsert operations now apply entity and related-row authorization rules.
- Row-restricted creates are refused by ORM, EF Core and custom mutation providers that cannot enforce row rules.
- In-memory write providers now enforce the same row rules as SQL providers.
- In-memory mutation providers support atomic batches.
- SQL mutation plans are sealed by the compiler and cannot be modified after compilation without being rejected.

## Semantic IR and authorization consistency

- Semantic operation graphs now preserve nested query options during conversion to and from canonical Semantic IR.
- Nested filters, ordering and pagination are retained during graph construction.
- Execution-plan fingerprints now include filter details.
- C# filter fingerprints distinguish field, operator and value.
- Java mutation-plan fingerprints distinguish `And` and `Or` conditions.
- C# and Java in-memory readers no longer allow missing claims or values to satisfy row rules.
- Null join keys no longer match.
- In-memory rule comparisons now follow consistent write-rule semantics.
- Missing values no longer satisfy `!=` or `NOT` conditions.
- In-memory `IN` conditions no longer select rows with missing values.

## Access control infrastructure

- Added provider-neutral access verification contracts in C# and Java.
- Introduced `AccessDescription`, `AccessGate`, inspectors, capabilities and `ExecutionApproval`.
- Access gates now cover context values bound into execution artifacts, including tenant identifiers.
- Approval operations validate context values and reject missing or unsupported values.
- Execution approval checks detect changes to previously authorized context values.
- Verified contexts are returned as read-only copies.
- SQL read access inspection contracts support PostgreSQL and SQLite.
- Neutral access verification checks root sorting, pagination limits and offsets against execution manifests.

## In-memory providers

- Added C# and Java in-memory write providers.
- Write providers enforce row authorization rules consistently with SQL execution.
- Mutation batches execute atomically through the mutation engine.
- Java provider tests cover in-memory, SQLite and PostgreSQL write execution.

## Federation conformance

- Added a Java runner for the grounding-500 scenario suite.
- C# and Java grounding runners use the same baseline.
- Additional grounding scenarios cover record discovery, clarification, ambiguous subjects, unsupported conditions and request interpretation.
- Semantic grounding evaluation now reports missed clarifications and grounding-to-conversion occurrence mismatches separately from incorrect commitments.
- The suite B and C conformance harnesses now also run in C#, held to the same baseline files as Java.
- The grounding-500 suite now runs on every commit to `main`, so it has run before a release tag is created.

## Benchmarks

### Customer360 read benchmarks

- Added Java read benchmark execution alongside the existing C# implementation.
- Java benchmarks compare `foundgine-java` and `web-api-deterministic-java`.
- Both languages use matching scenarios, authorization rules, scoring and domain hosts.
- Benchmark reports include median elapsed time per scenario and execution arm.
- Reports include wall-clock time per run and for the complete benchmark.
- Reports identify scenarios where C# and Java differ in status, verdict or returned customers.
- Added infrastructure cost-rate placeholders for the Java benchmark implementations.

### Customer360 mutation benchmarks

- Added Customer360 mutation benchmarks covering typed and plain-English onboarding.
- C# and Java benchmark implementations support model-free execution.
- Added comparative reporting for the two implementations.

### Benchmark warm-up

- Added warm-up support for model-free read and mutation benchmark arms in C# and Java.
- C# supports `-Warmup`.
- Java supports `--warmup`.
- Benchmark reports distinguish first-call timing from warmed-up execution.
- Agent benchmark arms are not warmed up.

The Customer360 benchmark scripts now run Java benchmark arms by default and require JDK 21 and Maven. Use `-SkipJava` or `--skip-java` to omit Java execution.

## Command line and code generation

- The C# CLI `ask` command now exits 1 when a request does not complete, matching Java and `ask-http`. Scripts that expect 0 need updating.
- The federation generator now reads `Scenarios.yml`, so Customer360 scenario tests are generated on case-sensitive file systems.

## Retrieval providers

- Improved Apache AGE `GraphSimilarity` retrieval in C# and Java.
- Graph labels are now quoted correctly.
- Queries are passed to `cypher()` as constants, while reference identity is bound as a parameter.
- Retrieval scores are projected before ordering.
- Connection handling now uses the same connection for `LOAD` and `search_path`.
- Apache AGE `search_path` is configured using `SET LOCAL` within a rolled-back scope, preserving pooled connections and caller-managed transactions.

## Documentation

- Added `docs/AUTHORIZATION-OPERATION-GRAPH.md`, describing recursive semantic authorization, provider-plan lowering constraints, dispatch-time freshness, authorization ambiguity and distributed dispatch considerations.

## Breaking changes

Review these changes before upgrading.

### SQL execution

- SQL read and mutation plans must be produced by the Foundgine SQL compiler.
- SQL read plans require a compiler-produced execution manifest.
- Manually constructed or modified SQL plans are refused.
- SQL providers now enforce a 10,000-row default maximum. Configure `maxRows` in C# or `withMaxRows` in Java to change it.
- Limited or offset queries involving row-multiplying child relationships cannot sort by related fields.
- Such queries must sort by root fields or root aggregates.

### Mutation authorization

- Creates and upserts that omit fields required by write rules, such as tenant identifiers, are refused.
- Missing values are not automatically populated from caller claims.
- `MutationRowRules` now includes a `Values` component.

### In-memory authorization

- Rule comparisons now follow write-check semantics.
- `!=` and `IN` no longer match rows with missing values.
- Missing claims and values cannot satisfy row rules.

### Federation

- The C# CLI `ask` command now exits 1 when a request does not complete.
- A request that claims a role in its wording is now `DENIED`.

### API compatibility

- `AccessOutput` and `Output` have new optional members.
- `StorageEntity` has new optional members.
- `FoundgineGatewayApprovalEvidence` has new fields. Java record-pattern deconstruction must be updated.
- `MutationRowRules` has a new `Values` component.

## Upgrade considerations

- Review custom SQL compiler implementations. Custom compilers returning their own `SqlPlan` objects are no longer accepted by the standard SQL execution boundary.
- Review custom authorization policies. Export authorization requires `IExplicitNamedOperationPolicy`.
- Review custom mutation providers to ensure they enforce row-level authorization rules.
- Enable `CursorOutputs` or `cursorOutputs` only when the host explicitly permits exposing the corresponding cursor values.
- Existing outstanding approvals for filtered mutations may no longer be valid because mutation plan fingerprints have changed.
- Retries using idempotency keys recorded before the upgrade may also be refused. Re-approve affected operations or reconcile earlier executions before retrying with new keys.
- Review Java code using record-pattern deconstruction for `FoundgineGatewayApprovalEvidence`.
- Review application assumptions around the new SQL result-size limit and pagination behavior.
- Update scripts that expect the C# CLI `ask` command to exit 0 when a request does not complete.
- Remove role claims ("as an admin") from request wording. Identity and claims come from the caller's credential.

## Version alignment

The following release-facing components are aligned to version `3.5.1`:

- NuGet packages.
- Maven packages.
- MCP manifests.
- Adapter registry.
- Generated outputs.
- Release documentation and version references.

The Enterprise CI workflow builds against the `v3.5.0` tag.

## 3.5.0 — December 28, 2026

### Version alignment
- All .NET, Java, TypeScript, Python and WebAssembly package versions, MCP manifests, adapter registry, generated outputs and release-facing pages are 3.5.0.
- `enterprise-ci.yml` builds against the published `v3.4.11` tag.

### Upgrade notes
- Java advanced supply chain sample: approval now gates writes over HTTP, GraphQL and MCP. `mode: execute` is refused. `approve` and `execute_approved` need a named user (`X-Foundgine-User`, demo only), and the approver cannot execute. To migrate, approve as one user, then send `execute_approved` as another with the same tenant and role. The named approver is the recorded actor, so a customer can approve an order for their own account. The sample now signs a short-lived warrant for the executor, so the mutation engine checks self-approval itself instead of having that check switched off.
- C# advanced supply chain sample: approval now gates writes over GraphQL and MCP. `execute`, including an omitted `mode`, is refused, and the approver cannot execute. To migrate, approve as one user, then send `execute_approved` as another with the same tenant and role. The mutation runs as the approver, so customers can still write their own orders. The sample now runs writes through `FoundgineMutationEngine` with approval required, so the engine itself refuses direct and self-approved execution.

### Positioning
- Package READMEs now open with an introduction to the repository, where to start and what Foundgine can do. The main README has a start-here table and a capability list.
- The README, website home page, social preview image and site descriptions now say in plain words what Foundgine is for: AI or any caller can ask your business, and your data rules stay in control.

### CI
- The hash-locked code generator build uses `setuptools` 84.1.0 and `wheel` 0.46.3 (with `packaging` 26.4), fixing three Dependabot alerts.
- A new `Retrieval extensions` workflow runs the C# `pg_search` and Apache AGE retrieval tests weekly or by hand, and fails if any selected test is skipped.
- Publishing to NuGet now requires the federation database tests, the federation sync workflow and the federation Temporal end-to-end test to pass on the release tag. Maven Central runs the same database tests from the shared workflow.

### Added
- C#: `MutationApprovalHandleStore.TakeAsSecondPerson`, which takes an approval for someone other than its approver.

### Fixed
- C# and Java: an exception from an MCP audit sink is no longer discarded silently. The audited operation still succeeds. C# counts each failure on `foundgine.mcp.audit.sink_failures` (meter `Foundgine.Runtime`) and traces the first and every hundredth; Java logs the same sample through `System.Logger` (`com.foundgine.mcp.audit`).
- CI: `MutationDatabaseTest` (Customer360 federation) never ran, because no workflow set `FOUNDGINE_TEST_JDBC`. A new `java-federation-postgres` job runs it, and publishing to Maven Central requires it.
- CI: the federation test filter now names subpackages (`com.foundgine.federation.**.*Test`).

### Changed
- Website: the home page headline and opening paragraph now describe the same output as the README. The home page title, description, structured data and social preview image now match it.
- Claims audit and the verified claims page: partial review of the 3.4.11 source. They now note that the Customer 360 cost report is not in the repository and that mutation approval is off by default.
- `tools/build-verified-page.py` matches the published audit again.
- The versioning rule in `docs/VERSIONING.md` is in force for releases after 3.4.11.
- `foundgine-aot-generator` no longer carries its own copy of `FoundgineAotProcessor`; the processor comes from its `foundgine-providers` dependency. The module keeps the parity test.
- README: the opening paragraph says what YAML generates today.

## 3.4.11 — December 27, 2026

This release changes behaviour on purpose, to improve the API and replace a flawed design. Where you need to change something, the entry says how to migrate.

### Version alignment
- All .NET, Java, TypeScript, Python and WebAssembly package versions, MCP client manifests, adapter registry entries, generated outputs and release-facing install examples are aligned to 3.4.11.
- The enterprise CI compatibility build now targets the previous published release, `v3.4.10`.

### Added
- Python, TypeScript and WebAssembly clients: `gateway` and `graphql` clients. In Python, `FoundgineSyncClient` has them too.
- Java: `FoundgineTemporalMcpTools` exposes workflow start, status, cancel and, when the host supplies an approver check, decide as MCP tools.
- C#: the same workflow tools over MCP (`AddFoundgineTemporalTools`), with a new `IFoundgineWorkflowControl` seam.
- C# and Java: Temporal over GraphQL (`startWorkflow`, `workflowStatus`, `cancelWorkflow`, and `decideWorkflow` only with an approver check). C#: `AddFoundgineTemporalGraphQL`. Java: `FoundgineTemporalGraphQL.route`.
- Java: the open intent is now in the library over HTTP (`FoundgineIntentHttpRoutes`), MCP (`FoundgineIntentMcpTools`) and GraphQL (`FoundgineIntentGraphQL`), matching C#.
- C# and Java: an open workflow intent over HTTP, MCP and GraphQL, grounded by a host-supplied `IFoundgineWorkflowIntentPlanner` and off unless configured.
- Require approval for every mutation (C# `FoundgineOptions.RequireMutationApproval`, Java `requireMutationApproval(true)`): the mutation engine refuses direct execution, so GraphQL, direct callers and any other route through the engine cannot change data without an approved execution. Off by default.
- Two-person gateway approval (C# and Java): register `FoundgineGatewayApprovalOptions(IsApprover: ...)` (C#) or pass an approver predicate to the service (Java). A different eligible subject in the same tenant executes the handle. The mutation runs under that approver's security context, and the receipt's approved-by field names the creator, whose permissions are not checked again. Custom stores must implement `ITwoPersonFoundgineGatewayApprovalStore`. No schema change.
- Java: `FoundgineIntentMcpTools.addTo` has an overload that takes the host's correlation id.
- C#: `FoundgineIntentMcpTools` now accepts the host-owned `IFoundgineCorrelationIdProvider`, matching Java's host-supplied correlation-ID supplier. Missing or blank values generate an ID; unsafe values fail closed.
- Java: `FoundgineIntentGraphQL.route` has an overload with a mutation dispatcher that adds `foundgineMutation(mutation: Any!): Any`.
- C#: `FoundgineIntentMutationGraphQLResolver` adds `foundgineMutation(mutation: Any!)` over the application's `IFoundgineMutationDispatcher`.
- C#: `foundgineIntent` and the library `foundgineMutation` use the request's `X-Correlation-ID`, or generate one, and reject an unsafe value.
- Java: `GatewayHttpRouter.withErrorBodies` opts in to JSON error objects on the router's own 401, 403, 404, 405 and 500 responses. The default is still a status only.
- Java advanced sample: the `/intent` HTTP routes and the `foundgine_intent` MCP tool now use the library adapters.

### Changed
- Java advanced sample serves GraphQL through the library route. `foundgineIntent(mode, intentJson)` is now `foundgineIntent(intent: Any, mode)`, `foundgineMutation(mutationJson)` is now `foundgineMutation(mutation: Any!)`, results are JSON values instead of `outcome`/`data` wrappers, failures are GraphQL errors with `extensions.code`, and an unknown tenant or role is HTTP 403.
- C# `POST /federation/intents` answers in the shape of `MapFoundgineWorkflowIntents`. A start returns 202 (200 if it already existed) with `{ workflowId, alreadyExisted }`; the plan is no longer returned. An intent that cannot be grounded is 422 `{ error }`. Intents and payloads over 64 KiB are refused.
- Java supply chain advanced sample: the read path applies the library's open-intent rules (`FoundgineOpenIntent`). An intent that cannot be parsed is now reported only as "The intent is not valid.", read intents over 64 KiB are refused on every protocol, mode is case-insensitive and a blank mode means `execute`.

### Security
- Mutation engine (C# and Java): `ExecuteApprovedAsync` / `executeApprovedAsync` refuses an approval whose approver is also the executing subject, and one whose request has no security context or a blank subject. Both are allowed only when the host opts out with `SelfApprovalAllowed = true` (C#) or `withSelfApproval(true)` (Java). The Agent Framework adapter opts out because a human approves each call there.
  - **Migrating, two people:** before executing, attach the executor's authenticated security context to the approval's request. C#: `approval with { Request = approval.Request with { Security = executor } }`. Java: rebuild `MutationPlanApproval` with `new SemanticMutationRequest(approval.request().graph(), executor)` and the other components unchanged. The executor's subject is compared exactly with `approvedBy`, so use the same identifier form for both.
  - **Migrating, self-confirmation:** set the opt-out in host code, only where a human really confirmed their own change and no model or agent can reach both calls. Never set it from model or request input.
  - The Java supply chain advanced sample opts out, because it authenticates a tenant and role and not a person.
- Gateway approval handles can only be executed by their creator, so creating one is now refused unless the host opts in: register `FoundgineGatewayApprovalOptions(AllowSelfApproval: true)` (C#) or construct the service with `allowSelfApproval` (Java). For two-person approval see Added below.
- Temporal approval steps (C# and Java): the process initiator, and decisions without `DecidedBy`, can no longer approve. Rejections are unaffected. A step can set `AllowInitiatorApproval` / `allowInitiatorApproval`. Workflows recorded before this change replay under the old rule.
- Supply chain samples: `approve` is refused over MCP. Direct `execute` still needs no approval, so approval in these samples is not a gate.
- MCP mutations: the caller who approved a token can no longer execute it (C# and Java). `foundgine_mutation_approve` is model-callable, so one identity could approve its own change. Hosts whose approve tool is not reachable by a model can opt out with `allowSelfApproval: true` (C#) or `allowingSelfApproval()` (Java).
- `FoundgineMcpApprovalTokenPolicy.ValidateAndConsume` / `validateAndConsume` now takes the executing subject.
- `ToolCallGovernor.ResumeAfterApproval` (C# and Java): an approval is now single use, bound to the tool and caller it was opened for, needs approvers other than the caller, and policy and tool status are checked again. It does not cover call arguments, which the governor never receives.
- `ApprovalRequest` counts distinct approvers, and `ApprovalStatus` gains `Consumed`. `IApprovalStore` requires `TryConsume` / `tryConsume`; custom stores must implement it as one atomic update.

## 3.4.10 — December 23, 2026

### Version alignment
- All .NET, Java, TypeScript, Python and WebAssembly package versions, MCP manifests, adapter registry, generated outputs and release-facing pages are 3.4.10.
- `enterprise-ci.yml` builds against the published `v3.4.9` tag.

### Added
- `foundgine-codegen` Python package (`tools/build-codegen-package.py`): `generate_solution` and the `foundgine-codegen` command turn an app generator setup into a solution (workspace, .NET projects, and C#/Java contracts, entities, handler interfaces, platform manifests and scenario tests). Published to PyPI from this release by `python-build.yml`.

### Changed
- App generator: "Generate all the projects" runs that package in the browser (Pyodide), so Java setups now get generated code. If it cannot load, the page falls back to the basic .NET workspace.

### Website

- Home page: the "Build once. Grow further." section is now a single tile in plain words. The six cards, YAML strip and measure box moved to `docs/wiki/why-foundgine.md`.
- Home page: "Build once. Grow further.", "What Foundgine enables" and the YAML-driven architecture block are now one concise section (six cards, a four-step YAML strip, the measure box). The longer YAML "Used by the samples" text moved to `docs/wiki/yaml-driven-architecture.md`.
- Home page now ends after the Customer 360 sample. The KEDA scale-out section, request demo, AI agents, integrations, test results, smallest sample, security tests, technical overview, developer guides and YAML walkthrough moved to the new `/explore/` page with the same section anchors; links to them across the site point to `/explore/#...`.
- Home page: the YAML-driven architecture block is merged into the "Build once. Grow further." section, and the "Scale out with KEDA" section moved out of the home page into `docs/wiki/scaling-with-keda.md`.
- Home page: removed the "Model your business once" block (its text now lives in `docs/wiki/why-foundgine.md`) and merged "What Foundgine enables" into the "Build once. Grow further." section. The `#business-solutions` and `#why-foundgine` anchors are kept.
- Home page reordered, with the model-once block merged and made readable; Customer 360 diagram and 5-repeat results added.
- New evidence page `/agent-benchmark/customer360/` with all 14 test questions, method and limits.
- `tools/apply-site-template.py` no longer rewrites the home page.

### Added
- `codegen/generate.py` now writes scenario tests for a federation to `codegen/output/<name>/tests/` (C# and Java) from `definitions/scenarios.yaml`.

### Fixed
- Restored the supply-chain workflow, composition, service and Evidence definitions under `codegen/input/supply-chain/definitions/`, which were missing, and regenerated the supply-chain output.
- Code generator: an alternate root used by `targets` no longer compiles the sample's own platform contracts against it.
- Platform tests read only files declaring `apiVersion` as platform contracts, which fixes the `CONTRACT_API_VERSION` failures.
- `java-build.yml` and `Foundgine.E2E.Tests` read the workflow plan from `codegen/output/supply-chain/platform/`; `platform-build.yml` now also runs for changes to the supply-chain definitions, output and code generator.

- Fixed: the Signed source release gate read only the first 100 check runs of a commit, so it could report a check as missing. It now reads every page.

## 3.4.9 — December 15, 2026

### Version alignment
- All .NET, Java, TypeScript, Python and WebAssembly package versions, MCP manifests, adapter registry, generated outputs and release-facing pages are 3.4.9.
- `foundgine init` (Python reference and .NET tool) and the app generator templates now reference Foundgine 3.4.9 in new workspaces (previously the unreleased 3.5.0).
- `enterprise-ci.yml` builds against the published `v3.4.8` tag (previously `v3.4.7`).
- Generated outputs and fingerprints were regenerated; this also clears a stale line in the SupplyChain Java README. The claims audit points at the current location of `SecurityExecutionContextProviderExtensions.cs`.

### Log forging (CodeQL cs/log-forging)
- `FoundgineIntentBoundaryHooks.OnAfterIntentError` removes carriage returns and line feeds from the correlation id with an explicit `Replace` after the existing control-character strip, so CodeQL recognizes the sanitizer. Behavior is unchanged.

### Release signing and fuzzing
- npm packages (`@foundgine/typescript`, `@foundgine/wasm`) publish with `--provenance`; PyPI publishing sets `attestations: true`. Maven artifacts were already GPG-signed. NuGet author signing and build attestations for NuGet and Maven are not done; see `docs/security/RELEASE-SIGNING.md`.
- New Hypothesis property tests for the Python SSE parser (`src/python/tests/test_sse_properties.py`); `hypothesis` is a dev dependency of the Python SDK.

### Security: dependency advisories
- `src/wasm/Cargo.lock`: `serde_json` 1.0.154 to 1.0.157 (RUSTSEC-2026-0649, RUSTSEC-2026-0650, RUSTSEC-2026-0659).
- `foundgine-langchain4j` no longer overrides `langchain4j.version` with 1.0.0, which pulled in an `opennlp-tools` inside the ranges of GHSA-4v8g-86x5-3vrc, GHSA-659w-93r5-9j6m and GHSA-cx4m-2p55-rw7j; it inherits the parent's 1.24.1.
- `foundgine-spring` no longer overrides Spring Boot 4.0.7 and Spring Framework 7.0.9 (Tomcat 11.0.22 and Jackson 3.1.4 were affected by the Tomcat advisories GHSA-5v3h-fjv2-54fg, GHSA-9xv2-5v5q-p794, GHSA-f525-44xv-f2qj, GHSA-gcx9-497g-6cp6, GHSA-h3x4-894j-xpx5, GHSA-h792-v28v-ppgr, GHSA-mqg3-r7h5-24x4); it inherits the parent's Spring Boot 4.2.0 and Spring Framework 7.1.0.
- `temporal-sdk` brings in Guava 33.4.x-android and Micrometer 1.9.x (GHSA-xxph-c9ww-hj94, GHSA-g3pr-3p32-fp23): `src/java/pom.xml` and the generated `codegen/output/*/java/pom.xml` (from `generate_java.py`) now manage `guava` 33.8.0-android and `micrometer-core` 1.16.9.
- `spring-shop` comparison baseline: Spring Boot 3.5.0 to 3.5.16 with `tomcat.version` 10.1.59, `jackson-bom.version` 2.21.10 and `log4j2.version` 2.25.5 (GHSA-qv9r-c865-cp47 and the Tomcat and Jackson advisories above). Not fixable on Spring Framework 6.2.x: GHSA-j9f9-w8pj-32f8 and GHSA-pc63-qcmh-9cmg, which are fixed only in Spring Framework 7.0.9 and later.
- Workflows and `codegen/requirements.txt`: `PyYAML` and `jsonschema` are pinned to exact versions.

### App generator form: simple by default, hard concepts on request
- The form's first block (entities, fields, relationships, intents) now produces only entities, a PostgreSQL binding and the questions you list. Multi-tenancy, permission claims, roles, related-record composition and create/update/delete are each switched on by a checkbox whose settings appear only when it is ticked; an unticked box leaves no trace in the YAML or the brief. **Behaviour change:** earlier versions always added a `TenantId` column, tenant claims, a same-tenant policy and (for `has many`) a composition.
- New choices: identifier type (int32, int64, uuid; foreign keys follow it), snake_case or as-declared table and column names, schema name, roles (`definitions/authorization.yaml`, deny by default, with a tenant row filter when tenancy is on), `name*` required and `nickname?` optional fields, `Customer (aka client)` aliases, and REST, GraphQL, MCP, Temporal, Redis, Elasticsearch, pgvector, Kafka and Keycloak choices recorded under `features` in `foundgine.yaml`.
- The page shows what is included and what is left out as you type, and the brief gains a Scope section that tells the assistant not to add what was not requested.
- SQL Server is not offered: the schema lists it, but the platform compiler and code generator have no binding for it (`IMPORT_ASSET_KIND_UNSUPPORTED`), so any other database is bound as PostgreSQL with a warning.
- `tools/check_workspace_yaml.py` also reads and checks `authorization`. New `codegen/tests/test_app_generator_options.py` and `spec_form_ui.js`.
- `foundgine init --from` now carries the `features` block of the downloaded `foundgine.yaml` into the workspace (name, namespace, version and languages stay the tool's; no `features` in the download keeps the template's). Python reference and .NET tool use the same text rule; the .NET change is **not compiled or run** (no SDK available), and `tools/test_dotnet_cli.py` has a parity test for it.
- Not done: the generated .NET host does not read `features` yet (checkpoint 3).

### Codegen: definition sets
- `SupplyChain` domains moved to 4851-4853 (owner APIs 4861-4863): its former 4811-4813 collided with Customer360's owner write APIs. `definition_sets.py` now claims domain port and domain port + 10 for every set.
- New `codegen/output/<Set>/run/` (`generate_run.py`): docker-compose (PostgreSQL, Kafka, Temporal), env, build, up/down scripts for bash and PowerShell. Project metadata (license, URL, SCM, description) is written into the generated `pom.xml` and `Directory.Build.props`.
- `codegen/input/<Name>/` holds one federation per folder and `codegen/output/<Name>/` its generated code; `codegen/generate.py` generates every set (`--only` limits it). Sets must not share ports (including the owner-API port, domain port + 10), event topics or connection-string secrets, and the folder name must equal `domain.name`.
- New second set `SupplyChain` (procurement, logistics, compliance; `supplier-health` workflow and composite) with conformance scenarios and two tenants of seed data. `Customer360` is unchanged.
- The stitching worker, task queue, ports and conformance checks now come from the definitions: `Foundgine.Federation.CustomerHealth` is `Foundgine.Federation.Stitching` and `FederatedCustomerHealthRequest` is `FederatedIntentRequest`. `scenarios.yaml` now needs `identityField` and `boundary`.
- Fixed: the Java `api` command defaulted to `finance-api` and port 4812; `--service` and `--port` are now required. The C# default plan lookup follows the definition set instead of `Customer360`.
- Fixed: the conformance runners (Java and C#) compared `domains` in order, which only worked because Customer360's domains are alphabetical; expectations are now compared sorted, like `options`.
- Tests: `test_definition_sets.py` (discovery, collisions, no cross-set names in generated code) and `test_sync_supplychain.py` (the SupplyChain composite against PostgreSQL).
- Customer360's migration headers still name the old `codegen/input` path on purpose: changing them would break the checksum of databases that already applied them.

### Samples
- Moved every YAML-driven sample under `codegen/input/`: `codegen/input` is now `codegen/input/Customer360`, `src/samples/supply-chain` is `codegen/input/supply-chain`, and `src/platform/examples` is `codegen/input/platform-examples`. Generators, hosts, tests, project and CI paths follow; the platform examples' generated manifests were regenerated (their fingerprint covers the source paths).
- The codegen emits each service only in the language of its domain `host:` in `integration/enterprise.yaml` (optional `serviceHosts` for the stitching worker), and generates metadata-driven contract tests for both the Java and C# solutions.

### Implementation tracking
- Added `IMPLEMENTATION-PLAN-enterprise-platform.md` as the acceptance plan for the 17-area enterprise platform scope. It records the supplied archive baseline, verified offline checks, implementation gaps and explicit build/infrastructure blockers. This is a planning and audit change; it does not claim the outstanding platform features are implemented.
- Reconciled the current outstanding-work index with the supplied source tree, preserved the prior checkpoint notes under `docs/implementation/archive/`, corrected three broken local documentation references, removed Python interpreter caches from the source archive, and regenerated the repository index. Link audit and repository-index freshness checks pass.
- Added a command-level verification record distinguishing passing Python/Java 21 checks from blocked .NET, Maven/JDK 27, Temporal, database, Kafka/CDC, Redis, CI and release gates.

## 3.4.8 — December 13, 2026

- Fixed: the C# YAML compiler rejected platform services, model ownership and column names that Java accepts, so the C# CRM and Support federation domains failed to start. C# now applies the same platform rules as Java, checked against the shared fixtures.
- Fixed: website YAML samples were unreadable (light text on a white background) on desktop and mobile; they now wrap on small screens.
- Fixed: the runtime telemetry tests counted executions from other tests running in parallel, so `Cancellation_is_not_an_error` could fail.
- The security test verifier now reports which test reports ran the neighbouring classes of a file that never ran, and how any result mentioning the missing class was recorded.

### Documentation and website: enterprise platform positioning
- Technical overview: six new sections at the top (YAML platform, main sample Customer 360, federation identity and planning, composite sync with outbox/Debezium/Kafka, federation security, generated artifacts and running it), with a New-in-3.4.7 callout, sidebar group and a header dropdown group on every site page.
- New `docs/FEDERATION.md`: the complete explanation of the Customer 360 federation (the main sample). README, Getting started, the samples page, the landing page (new Main sample section and CTA), `llms.txt` and mkdocs navigation now present it as the main sample.
- Reframed the opening of the README, `docs/README.md`, Why Foundgine, Architecture, the wiki index, Application categories, `llms.txt`, `llms-full.md` (repository and site copies), `mkdocs.yml`, `CITATION.cff` and the site metadata: Foundgine is presented as an enterprise platform that compiles YAML-declared models into governed backend APIs and stitched workflows, with the semantic layer as one part of it.
- Landing page: new "From a few lines of YAML to a backend API, a workflow, or both" section with a five-tab sample (Model, Backend API, Stitching, Workflow, What you get) trimmed from the Customer 360 definitions, a plain-language explanation of what is generated today, and an explicit status note (complete EF Core/JPA entity generation and a ready-to-run API host from YAML remain planned). New `docs-site/assets/yaml-tabs.css` and `yaml-tabs.js`.
- README and Getting started gain a YAML walkthrough; the What-is-Foundgine page gains a "What you get from a YAML description" section.

### Domain API intent hooks (C# and Java)
- Java gains the C# domain API hooks: `FoundgineIntentBoundaryHooks<TPrincipal>`, `FoundgineIntentScope` and `FoundgineHookedIntentHandler`, wrapping reads and mutations. Hooks run only when a caller is present, the before hook runs before the application boundary authorizes the intent and may only continue or reject, and the after hook always runs, cannot change the outcome and has its own failures reported through `onAfterIntentError`.
- New shared vectors `src/conformance/intent-hook-lifecycle-scenarios.json` (16 scenarios: read and mutation, each with success, rejection, rejection with a failing after hook, a hook returning success, a throwing before hook, a failing handler, a failing after hook and an absent caller), driven by `FoundgineIntentBoundaryHooksLifecycleConformanceTests` (C#) and `FoundgineIntentBoundaryHooksLifecycleConformanceTest` (Java), plus `FoundgineIntentBoundaryHooksTest` for Java.
- Documented the hooks in the C# and Java runtime READMEs and added the vectors to the conformance README.
- New `FoundgineIntentHandlerBase<TCaller>` (C#) and `FoundgineIntentHandlerBase<TPrincipal, TCaller>` (Java): a template for an application's intent handler. It owns the absent-caller and authentication checks, intent validation, the operation switch, cancellation and a single overridable failure classification with fixed, caller-safe messages; an application supplies only caller resolution and the execute, explain and capabilities operations. Mutations stay off until the application opts in. Shared vectors `src/conformance/intent-handler-base-scenarios.json` (19 scenarios, including a handler that returns no result and an unparseable value) are driven by `FoundgineIntentHandlerBaseTests` (C#) and `FoundgineIntentHandlerBaseTest` (Java, each scenario both thrown synchronously and failed asynchronously).
- Java `FoundgineIntentHandlerBase`: a handler that returns a null `CompletionStage` is now classified as a failed result (as in C#) instead of throwing out of `handleAsync`, and `Error`s such as out-of-memory propagate instead of becoming a result. Two shared scenarios (`execute_null_result`, `mutation_null_result`) pin the null-result behavior in both runtimes. The Java default classification also maps `DateTimeParseException` to INVALID_INTENT, matching C# `FormatException`, pinned by `execute_parse_failure`.
- The two supply-chain sample handlers (`SupplyChainIntentHandler` in C#, `SupplyChainRuntimeIntentHandler` in Java) now extend the base classes and keep only caller resolution, the three read operations, mutations (Java) and their status-to-outcome `Classify`/`classify` override. Behavior changes to be aware of: a null principal in C# now returns Unauthenticated instead of throwing `ArgumentNullException`; the Java sample's mutations-off answer is the template's `mutation_not_supported` (was `mutation_not_configured`); and a `CancellationException` in the Java sample now propagates instead of becoming a failed result.
- `FoundgineHookedIntentHandler.wrap(handler, hooks)` (Java) is the counterpart of C#'s `AddFoundgineIntentHooks`.
- Removed the unused `com.foundgine.runtime.api` package from the Java runtime (`DryRunResult`, `PlanApproval`, `IFoundgine`, `IFoundgineExecutor`, `IFoundgineMutations`, `FoundgineMutationExtensions`): stale copies of the types in `com.foundgine.runtime`, imported by nothing.

### Tenant partitioning in the sync runtime (`src/federation`, Python)
- Every owned table, outbox, inbox and the projection's source and pending tables carry `tenant_id` as the first column of each primary key, unique index and foreign key, so the same business keys can exist in two tenants. `V1__*.sql` was regenerated rather than adding a V2: a database created from the earlier V1 fails the migration checksum check and must be recreated.
- The event envelope has a required `tenant` field and `schemaVersion` 2. Events without a valid tenant (empty, padded, not a string, over 128 characters) or with envelope version 1 are malformed and dead-lettered.
- Owner writes (`upsert`, `delete`) take an explicit `tenant` with no default. The projection consumer scopes every source, pending, composite and completeness query by tenant, and the composite's own events carry the tenant.
- `seed` reads `data.yaml` (tenant `dev-tenant`) and `data.<tenant>.yaml`; `seed` and `snapshot` accept `--tenant`. The demo and the CI demo check now produce 8 composites (6 + 2).
- New `TenantIsolationTests` cover colliding ids, per-tenant joins, counts, pending waits, timeouts, deletes, event versions, tenant-scoped foreign keys and invalid tenants.

### CI fixes (federation-sync checkpoint 10)
- Advanced Supply Chain sample (C#): every test failed in the `SupplyChainSemanticModel` type initializer because the YAML overlay declared `BusinessUnit.CompanyId` as `int32` while the host model uses the `CompanyId` value object. `CompanyId` is a join/dimension key like `Warehouse.BusinessUnitId`, so it is now `semantic: false` in `advanced/models/business-unit.yaml`; the host-discovered field (and its dimension) is unchanged.
- Advanced Supply Chain sample (Java): `YamlSemanticConfigurationCoverageTest.purchaseOrderFieldAliasesAreWeightedInYaml` looked for a `PurchaseOrder.SupplierId` semantic field, which `semantic: false` deliberately excludes. The test now asserts the weighted `vendor` alias on the `supplier` relationship (same as the C# `YamlConfigurationTests`), and the ignored property-level `aliasWeights` on `SupplierId` was removed from `advanced/models/purchase-order.yaml`.
- C# build workflow: the `Foundgine.Providers` package check now expects `Foundgine.Providers.Kafka.dll` (bundled since the Debezium/Kafka sync provider was added) in both the build and the publish validation.

### Generated files guard replaces the Repomix workflow
- Removed `.github/workflows/repomix.yml`, which regenerated `docs-site/repomix/`, the sitemap dates, `repo-index.json` and `REPO-MAP.md` on main and pushed (or opened a pull request) with `GITHUB_TOKEN`.
- New `.github/workflows/generated-files-guard.yml` (check name `Generated files are current`) runs `tools/pack-repomix.py --check` and `tools/generate-repo-index.py --check` on every pull request, merge group and push to main, with no path filter. A pull request that leaves either output stale fails. To fix it, run `python tools/pack-repomix.py && python tools/generate-repo-index.py` and commit the result. Add the check as required in the main branch protection to make it block merging.
- Sitemap `lastmod` dates of the bundles are no longer bumped automatically.
- Removed `.github/workflows/auto-migrations.yml` (Auto-generate migrations). `tools/migrations/auto-migrate.sh` stays for local use.
- Federation compiler (C# and Java): `extensions.foundgine.federation.workflows` was parsed and validated but missing from the allowed top-level fields, so any federation document with workflows failed with `Unknown field`. Fixed in both; the shared `valid/federation.yaml` fixture now compiles. Also fixed the C# build errors (missing `Grounding` param doc, duplicate `advanced.yaml` embed, xUnit analyzer errors) behind the YAML pipeline failure.
- C# solution: `Foundgine.Workflow` and `Foundgine.Workflow.Runtime` were referenced by `Foundgine.Extensions.Temporal` and `Foundgine.E2E.Tests` but missing from `src/csharp/Foundgine.sln`, so a Visual Studio solution build never produced their reference assemblies (`CS0006`). Added both. `ProductConfiguration.ConfigureProductContract` in the Advanced Supply Chain sample was declared without `this` but called as an extension method (`CS1061`); fixed.
- YAML Configuration Pipeline: dropped the enterprise CRM/ERP/workflow-metadata paths, steps and sample configs that no longer exist in this repository (the pipeline failed on the missing `crm.yaml`), and added the YAML-only Advanced sample tests to `run.sh` and `run.ps1`.

### Federated intent orchestration (`src/federation`, C# and Java)
- New C# library and CLI (`Foundgine.Federation`) and Java module (`foundgine-federation`, registered in the reactor) that plan one natural-language intent across independently owned domains (crm, finance, support), authorize each step against the caller's claims, and combine results by shared identity. Built on `Foundgine.Workflow` / `foundgine-core` grounding and composition; no third-party packages (the YAML reader is built in).
- Security: a request with a missing clause separator dropped all but one condition before planning, so a caller without the finance claim could get `COMPLETED` for a request that mentioned overdue invoices (the correct result is `DENIED`). Line breaks are now clause separators, and a clause that splits into two strong, different capabilities is rejected as `NEEDS_CLARIFICATION`. Regression scenarios: `line-break-separates-clauses`, `line-break-restricted-domain`, `missing-separator-needs-clarification`, `missing-separator-restricted-domain`. The missing-separator guard is a heuristic (thresholds in `Planner.SPLIT_MINIMUM_SCORE`) and does not catch a condition that is one token or scores below 0.35.
- Security: bearer tokens are compared in constant time (`MessageDigest.isEqual`, `CryptographicOperations.FixedTimeEquals`).
- YAML reader (both languages): an escaped backslash before `n`, `\t` and unknown escapes decode or fail correctly, a quote inside a comment no longer opens a string, a UTF-8 byte-order mark is ignored, and nesting deeper than 64 levels is rejected instead of overflowing the stack.
- Declarative model platform reuse: federation models declare `type` and `ownership.service`, and `definitions/integration/services.yaml` declares the owning platform services: one per domain with `events` (outbox topic) and `runtimeTopic`, plus a `customer-health-api` composite service with an inbox, subscriptions to the three domains and an inbox-gated composition (parts Customer and BillingAccount required, Requester optional) of the composite model `CustomerHealth@v1`. Declared only: there is no database, outbox, Kafka or Debezium wiring and nothing consumes the events. `src/federation/tools/platform_check.py` validates them with the reference `tools/yaml-pipeline/yaml_contract.py` (`platform_errors`) and requires the exact reason codes for 32 negative cases. The Java loader (`PlatformRules.java`) enforces the same rules (all of `platform_errors` except the db-integration rules) with the same reason codes, message text and order, driven by `services:` in `enterprise.yaml`, and `tools/platform_diff.py` compares its output with the Python reference over 32 cases (0 differences). Change capture is declared in `definitions/integration/capture.yaml`: Debezium relays each service's transactional outbox table (the platform schema keeps `publishing: transactional-outbox`, so the shared schema is untouched), checked by federation-specific rules (`capture_errors` in `platform_check.py`, `CaptureRules.java`, 6 more negative cases, 32 in all with 0 differences between Python and Java).
- Verified (Java 21 `javac`, .NET 10 SDK): both build with 0 warnings; 15 conformance scenarios pass in both with identical summaries; `tools/differential.py` 164 cases with 0 differences, 6 YAML edge cases, a BOM check and 6 YAML limit cases; `tools/platform_check.py` 0 failures.

### Grounded intent: downstream check on a lexical miss (UNCOMPILED)
- `DownstreamUnderstandingActivities` (+ impl, `GroundingTelemetry`, `Slf4jGroundingTelemetry`): on `UNSUPPORTED` grounding with a tenant, `GroundedIntentWorkflowImpl` probes the downstream domains, moves to `UNDERSTOOD_DOWNSTREAM` when one recognises the request and flags the miss via telemetry. Version-gated (`lexical-miss-downstream-v1`); no alias or vocabulary change; registered in `OrchestrationWorker`. `DownstreamUnderstandingTest` added. Not compiled or run (no Temporal SDK, JUnit or Maven here); syntax-level javac only.

### YAML platform extension for the declarative model platform (Python reference, shared fixtures)
- The one YAML contract (`schemaVersion: 1`, no new version) gains optional model `type`/`ownership`, property `references`, platform services, per-column `name`/`valueGeneration`, `identity` and `concurrency`.
- `tools/yaml-pipeline/yaml_contract.py` enforces ownership, one persistence asset and DbContext per service, topic naming, subscriptions, composition and composite cycles, cache keys and storage facts, with coded errors carrying the YAML path. The rules apply only to documents that declare a platform service or model ownership. New shared corpus `src/conformance/configuration/platform/` (1 valid, 24 invalid); the preflight asserts each invalid fixture's reason code. Spec: `docs/architecture/yaml-configuration-platform.md`.
- Java compiler (slice 2, UNCOMPILED): `FoundgineYamlPlatformValidator` ports the shape and `platform_errors` rules with the same `[code] $.path: message` format; `FoundgineYamlConfigurationCompiler` now accepts the new fields (model `type`/`ownership`, property `references`, `db.identity`/`concurrency`, column `name`/`valueGeneration`, platform services) and calls the validator; platform services (no `kind`) are skipped by the operation-service checks and the activation plan. New `FoundgineYamlPlatformConformanceTest` runs the shared platform corpus (reason codes and the canonical fingerprint). Python reference re-run against the 22 schema-valid fixtures: all as expected. Not compiled or run: the sandbox has no Jackson/JUnit jars, no Maven and no network; only a syntax-level javac pass (no non-dependency errors).
Java validator/compiler ported. Runtime routine not written. Spec section in `docs/architecture/yaml-configuration-platform.md`.
- Still open: C# compiler, sample migration. Cross-service foreign keys stay unenforced and `propertyMappings` stays allowed.

### Kafka CDC sync with Debezium (C#, new project `Foundgine.Providers.Kafka`)
- Change data capture instead of an outbox: a Debezium PostgreSQL source connector publishes the mapped entity tables (mapped columns only) and per-table Debezium JDBC sink connectors apply them to the subscriber's entity tables. No Kafka client library is used in the application; connectors are built and registered through the Kafka Connect REST API.
- Generated `BEFORE UPDATE` version guard, active only for the sink database role, so replays and reordering cannot overwrite a newer row. Deletes are not version-guarded and origin filtering does not apply to CDC events (see the project README).
- Wired into `Foundgine.sln` and bundled by `Foundgine.Providers.Package`. Tests: `Foundgine.Kafka.Tests` (9 unit tests, 2 PostgreSQL integration tests). Not compiled or run: the authoring sandbox had no .NET SDK, Docker or Kafka Connect. Java port not started. `foundgine_outbox` and `FoundgineOutboxDispatcher` are unchanged.

### Security: Microsoft.Bcl.Cryptography pinned to 10.0.16
- NuGet audit (NU1903, warnings as errors) failed restore of `Foundgine.GraphQL.HotChocolate.Tests` and the CoffeeBeanery benchmark API projects because transitive `Microsoft.Bcl.Cryptography` 10.0.2 is affected by GHSA-jhxf-6qff-p2jg (CVE-2026-128145, denial of service via crafted JSON/CBOR validation; fixed in 10.0.16). Each of the four failing projects, and the five other projects on JwtBearer 10.0.14 that are built outside the solution (HotChocolate.SupplyChain.BenchmarkApi and the four Shop projects), now reference 10.0.16 directly. The projects on JwtBearer 10.0.0 (Keycloak, Extensions.Package, Crm.Api) are not pinned.

### Offline harness: Security.Tests
- `run-semantics.sh` embeds a project's `src/conformance` resources and builds the ledger child process, so `Foundgine.Security.Tests` runs on .NET 8: 168 passed, 0 failed. `XunitShim.cs` gains `Assert.ThrowsAnyAsync`.

### Offline C# test harness (tools/offline-harness)
- `run-semantics.sh` builds Core and Runtime from source on a .NET 8 SDK in a scratch copy and runs a test project through `XunitShim.cs`/`DiShim.cs`/`LockShim.cs` with no NuGet. `PROJECT=` selects the project. Results: Semantics 584/0, Planning 198/0, Configuration 92/0, Intent.Json 10/0. The shim gained `Xunit.Sdk.XunitException`, `Assert.StartsWith/EndsWith` and `Record`. Not a .NET 10 run.

### Cardinality-ONE links no longer report `truncated` when complete (C#, Java)
- `StitchSession` now treats a read over a cardinality-ONE link as complete when it returns exactly one row per bound parent key (and no keys were dropped past `MAX_IN`). The CRM-to-ERP customer link (`take: 1`) therefore no longer lists `n1` in `truncated`. A ONE read that hits its take with fewer rows than keys, or with more rows than keys, is still reported truncated. MANY links are unchanged.
- Evidence changes: `answered.truncated` and `completed.truncated` for the `completed` case, and the dependent hashes of two failure cases, in `contracts/stitch-evidence/customer-fulfilment.v1.json` (regenerated from Java). C# rule mirrored and verified offline on a .NET 8 SDK (see OUTSTANDING-WORK item 23 for the scratch-build caveats).
- Three new stitch cases in `workflow-stitching.v1.json` (Contact → customer, ONE): one row per key is complete (single key, and take equal to the key count); more rows than keys is truncated. The existing "a full read is reported as truncated" case covers fewer rows than keys. Java 92/92 and C# 92/92 with byte-identical runner output; C# plan vectors 100/0 failed and stitch-evidence 7 cases 0 failed.

### Compiled YAML workflow steps run through the Foundgine runtime (C# and Java)
- New `Foundgine.Workflow.Runtime` (C#) and `foundgine-workflow-runtime` (Java) bind each compiled workflow step to `IFoundgineExecutor` as a `ReadIntent`: input bindings become `EQ` filters, parent keys an `IN` filter on the child join field, selections include hidden join fields, results are ordered by identity and read with a limit one above the cap. No hand-written SQL; authorization, planning, model-version isolation and the provider adapter all apply.
- Fail-closed before trust is resolved: read/query only, integration/adapter/provider must match a host binding, the `@label` release must be served, entity and fields must exist. The opaque security-context reference is resolved by a host resolver; missing or unresolved references are denied.
- Versioned engine resolver (runtime lease per step, retiring releases drain) and single-model resolver; `AddFoundgineCompiledWorkflows` (C#) and `FoundgineCompiledWorkflows.addFoundgineCompiledWorkflows` (Java).
- Generic executors pass the security-context reference to the operation port (`OperationCall.securityContextReference` added in Java, with the 6-argument constructor kept); C# now also checks hidden join fields come back, as Java already did.
- Verified offline: C# 9/9 tests (7 new, 2 existing) against a real `FoundgineEngine`; Java 8/8 new tests plus the existing `CompiledSemanticWorkflowTest`, compiled with `javac` outside Maven (Maven Central and Jackson unavailable; a test-only Jackson stand-in and JUnit stand-in were used and are not in the repo).

### Automatic migrations for C# and Java
- Fixed the CRM build error CS0246 in `CrmAuthorizationConfiguration.g.cs`: the `CrmActor` type named by `authorization.yaml` (`actor.type`) did not exist. Added `Crm.Api/Domain/CrmActor.cs` (`record CrmActor(string TenantId)`). Not compiled here (no .NET SDK).
- Added `tools/migrations/auto-migrate.sh` (`check` / `generate`) and `.github/workflows/auto-migrations.yml`: a model change without a migration now gets one generated by `dotnet ef migrations add` (C#) and the `foundgine-migrations` CLI (Java), committed back to same-repo pull requests, and checked on pushes to main. Destructive changes (drop table/column) are never committed automatically. Covers the C# and Java SupplyChain samples and the enterprise CRM (EF Core) and ERP (Flyway) streams; see `tools/migrations/README.md`.
- Enterprise: `scripts/register-efcore-migrations.py` registers new CRM EF migrations in `database-migrations.yaml` and regenerates the checksum catalog; `scripts/generate-erp-migration.py` drafts the next ERP Flyway migration from the expected-schema change (new tables, nullable columns, indexes only; anything else exits 4 for a hand-written migration).

### Enterprise: C# plan interpreter, hooks and cross-language stitch-evidence vectors (first build: SDK-free projects pass)
- First .NET build: `Values.IsList` compile fix; C# `OrderToCashWorkflowModel` reads `crm.vocabulary.v1.json` (embedded) like Java, because `CrmWorkflowMetadata.g.cs` lacked relationships declared only in crm.yaml, making the model digest (and so every evidence log) differ from Java. C# conformance 100/100 and 7 evidence cases x 3 runs identical to Java. Temporal-dependent C# projects still uncompiled (Temporalio package unreachable).
- CI (`enterprise-ci.yml`, `src/enterprise/.github/workflows/ci.yml`) runs `scripts/plan-conformance.sh`. `DriftCheck` compares relationships, so `workflow-conformance.sh` now fails on the known gap in the generated CRM metadata (YAML-only relationships missing); stale README and script-header lines about the generated CRM metadata fixed.
- Regenerated `repo-index.json` and `REPO-MAP.md` (4752 files); `scripts/validate-all.py` passes (YAML compile, generated-artifact drift checks, contract validation, 36 workflow-codegen tests).
- `scripts/workflow-conformance.sh` verified in both languages: 89 passed, 0 failed, identical Java and C# output (the C# model change did not disturb it).
- `OrderToCash.Checks` fixed and passing: its fake ERP rows lacked fields the concept now selects (ErpShipmentId, ErpInvoiceId, DueAt), the result is keyed by link name, and the single-row erp customer read is reported truncated (take 1), as in the Java evidence vectors.
- Added `temporal/dotnet`: `Enterprise.Orchestration.Plan` (SDK-free C# port of the plan core, including `onFailure`, settle-all `fanOut` and query hooks), `Enterprise.Orchestration.Plan.Conformance` (runs `contracts/workflow-conformance`), `Enterprise.Orchestration.Plan.Hooks` (`CustomerToCashHooks`, `StitchHooks`) and `Enterprise.Orchestration.Plan.Hooks.Checks`.
- `WorkflowJson.Canonical` now writes `JsonElement`, so evidence hashing no longer throws on rows deserialized by System.Text.Json.
- Added `contracts/stitch-evidence/customer-fulfilment.v1.json` (7 lifecycles, generated by the Java `StitchEvidenceVectors`) that the C# plan path must reproduce byte for byte, and `scripts/plan-conformance.sh`.
- Added `Enterprise.Orchestration.Plan.Temporal` (`TemporalPlanRuntime`, dynamic `PlanWorkflow`, `PlanRegistry`, `NativePlans`); the C# fulfilment worker serves `CustomerFulfilmentWorkflow` from its plan when `FOUNDGINE_NATIVE_PLANS` names it (off by default).
- Added C# `FailureTypes` (Java's rule, without .NET's `Exception` suffix) and made the handwritten C# `CustomerFulfilmentWorkflow` use it: it recorded `TimeoutFailureException` where Java records `TimeoutFailure`, which would have broken byte-identical evidence across languages.
- Verification (Java 21, no Maven): plan conformance 100 vectors, 0 failed; evidence vectors current; the Python reference verifies all 7 logs.

### Enterprise: one stitch-evidence lifecycle for the YAML plan and the handwritten workflow (Java)
- The workflow plan language gains `onFailure: <hook>` on `activity` and `fanOut`: the hook receives `{failures: [{index, type}]}` (failure type only, never the message) before the failure propagates or, for `bestEffort`, is swallowed. Queries may answer from a read-only hook (`{ type, hook }`) as well as an expression. The plan compiler validates both.
- `fanOut` now settles every item before failing and fails with the lowest-index failure, not the first to finish. The handwritten `CustomerFulfilmentWorkflowImpl` does the same, so both paths end with the same failure type whichever read completed first. Workflow-visible change for native plans (off by default): a failing wave now waits for its other reads.
- `customer-fulfilment.yaml` records failed reads through the new `stitch.failed` hook (`StitchHooks` → `StitchSession.readFailed`) and exposes the evidence through a `stitchEvidence` query, matching the handwritten workflow. This closes OUTSTANDING-WORK item 12.
- Added `FailureTypes`, used by both `TemporalPlanRuntime` and the handwritten workflow, so a timeout is recorded as `TimeoutFailure` on both paths (the plan path previously reported an empty type).
- Added `StitchEvidenceParityTest` (completed, skipped, failed, two failures in one wave, rejected: byte-identical evidence on both paths, unchanged by a replay or by reverse completion order) and seven conformance vectors (100 in total); the vector runner can assert hook calls (`expect.hookCalls`). Repaired `StitchPlanTest` and `CustomerFulfilmentWorkflowTest` fixtures that predated the checkpoint 26 model (link name `crm-customer-to-erp-customer`, `ErpShipmentId`/`ErpInvoiceId`/`DueAt`).
- Verification (Java 21, no Maven): `scripts/validate-all.py` passed; workflow-codegen tests 36 passed and `generate.py --check` clean; `scripts/workflow-conformance.sh --java` 89 passed, CRM model drift clean, 43 evidence cases checked; with plain `javac` and a JUnit-API shim, the plan conformance vectors (100, 0 failed) and 37 tests passed (`StitchEvidenceParityTest`, `StitchPlanTest`, `CustomerToCashPlanTest`, `NegotiationPlanTest`, `StitchSessionExecutionParityTest`); disabling the failure report made 3 vectors and 4 tests fail. `FailureTypes` type-checked against stub Temporal failure classes only.

### Enterprise: Java ERP persistence fields generated from YAML
- Extended the enterprise persistence generator to emit Java mapped-superclass bases for all 12 ERP entities from `entities.yaml` and `persistence.yaml`. Concrete entities now extend generated field bases and retain their constructors, getters, domain behaviour and nested composite id classes.
- Preserved the `AssignedIdEntity` lifecycle base for Shipment, Invoice and Payment through YAML `javaBaseClass` declarations. Generated `META-INF/orm.xml` maps inherited fields on the generated mapped superclasses and keeps table/schema and composite id-class metadata on the concrete entities.
- Added regression coverage for generated Java field declarations and inherited JPA mappings; updated persistence generation documentation.
- Verification: enterprise offline validation passed (16 persistence tests, 5 authorization tests, YAML/contract/vocabulary/workflow checks); generator drift check passed; targeted Java entity/base compilation passed on Java 21 with minimal JPA stubs. Maven/JDK 27 and real Hibernate/database tests remain pending.


### Advanced Supply Chain: remaining semantic metadata generated from YAML (C# and Java)
- Expanded the shared model YAML to own semantic field naming, dimensions, event markers and timestamps, minimum alias evidence thresholds, weighted field aliases, and the ProductComponent quantity field/capabilities/range. Added the missing semantic property declarations required by dimensions, aliases and event timestamps.
- Extended the JSON Schema and both C# and Java YAML compilers to validate and materialize weighted field aliases and the new semantic metadata. `Default` is now a supported YAML field capability. Java semantic compilation accepts host member-type overrides for richer Java types such as `OffsetDateTime`.
- Replaced the Product-only generated semantic adapter with `SupplyChainSemanticConfiguration.g.cs` and `SupplyChainSemanticConfiguration.java`, generated from all 17 model contracts. Both Advanced hosts register the generated typed metadata through `Foundgine.Core.Semantic` / its Java equivalent.
- Removed duplicate handwritten semantic declarations from the C# entity configuration files and Java `SemanticConfigurations` / `ProductConfiguration`. Those host files now retain persistence, identity mapping and connections; application-specific multi-hop traversals remain host-owned.
- Extended regression coverage for generated dimensions/events, alias weights, role authorization, and the ProductComponent quantity invariant. Updated architecture and sample documentation.
- Verification: YAML contract preflight passed (20 manifest fixtures, 17 valid and 3 invalid); Advanced sample validation passed (18 model documents, 17 logical models, 17 tables); C# and Java semantic generation drift passed; C# and Java authorization generation drift passed.

### Advanced Supply Chain: YAML-owned Product semantics and authorization (C#)
- Moved Product v1/v2 field semantics into the model YAML: required fields, the `Sku` / `PartNumber` alias, version-specific SKU patterns, `Category` filter/sort/select capabilities, `SafetyStock` capabilities and its version-specific range. Product category dimension metadata is generated from the YAML into `ProductSemanticConfiguration.g.cs`; the handwritten Product configuration now retains persistence, identity mapping and application traversals.
- Extended the C# and Java YAML semantic-model compilers to materialize field aliases, capabilities and pattern/range/temporal/currency/country-code constraints. Added validation for field metadata and semantic dimensions.
- Added `src/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml` as the source for the C# Supply Chain actor binding, role grants, tenant row filters, warehouse claim scopes, field exclusions/writes, relationship grants, named capability evidence and client-claim validation. `generate-supply-chain-authorization.py` emits the C# fluent runtime adapter; entity-local claim-scope declarations were removed. Host connection authorization remains in `SupplyChainModelConnections.cs`. The Java host's authorization adapter remains fluent in this checkpoint.
- Extended the YAML include/compiler path to load and validate the authorization document. Added generation drift checks to the YAML pipeline and regression tests for the Product contract and authorization declaration.
- Verification run: Python YAML parsing/include merge, `tools/check-advanced-yaml-sample.py`, and both generated C# drift checks passed.


### YAML contract: models are contracts, integrations bind them (contract, corpus, tooling and both compilers)
- A model is a pure contract (properties, semantics, security, operations with contracts and required claims). Integrations are standalone entries (`kind: db | api | workflow`, `model: Name@version`) that own the provider block, hooks and per-operation timeout/retry/endpoint/pagination policy. Integrations never expose routes of their own: a domain API exposes the open intent entry.
- Schema, fixture manifest (six valid, fourteen invalid fixtures, canonical fingerprints regenerated), both Advanced Supply Chain samples, the split and stitching fixtures and the CRM/ERP generated YAML follow this contract. `compile-enterprise-yaml.py` emits it with canonical type names (`boolean`, `uuid`).
- Added `tools/yaml-pipeline/yaml_contract.py` (include merge, semantic rules, canonical fingerprint) used by `validate_contract.py` and `check-advanced-yaml-sample.py`. Specification: `docs/architecture/yaml-configuration-v1.md`.
- The C# and Java YAML compilers now load this shape: `integrations` is a merged list section; models lose `classification`, `integration` and `hooks`; integrations are validated as their own list (kind and payload match, `Name@version` model reference, ids, hooks, per-operation policy, at most one integration per kind and one data-source integration per model); assets are checked through `integrations[].db.connectionRef`; the activation plan derives each model's binding and hooks from its integrations, and `ModelBinding.Classification` is the data-source integration's kind (`workflow` when there is none). The integration compiler reads endpoint, hooks, timeout, retry and idempotency from the data-source integration's `operations` map. Duplicate operation ids within a model are now an error.
- Verification so far: C# only, in an offline .NET 8 harness (shared fixtures and root fingerprints match the Python reference).

### Enterprise: executable workflow plans and a shared interpreter contract (Java; C# and Temporal adapter to follow)
- Split `crm/definition/workflows.yaml` and `erp/definition/workflows.yaml` into a root file with an ordered `include:` list and one file per workflow, the same layout as `Foundgine.SupplyChain.Advanced.Yaml`. Plans are `schemaVersion: 3` with `generation.mode` `native` or `deferred`.
- Four plans are now exact and executable (CustomerOnboarding, QuoteToOrder, ReturnProcessing, ReturnResolution): try/catch, detached compensation, best-effort reporting, signals, a 30-day wait, queries. BotNegotiation and CustomerFulfilment were completed afterwards (below); only CustomerToCash stays deferred.
- Added `docs/workflow-execution-contract.md`, the generator (`planio.py`, `expr.py`, `plan_ir.py`) producing `generated/workflow-ir.v1.json`, and an SDK-free Java interpreter (`com.enterprise.orchestration.plan`) behind a `PlanRuntime` port.
- Added shared conformance vectors (81 now) (`contracts/workflow-conformance`) run by a deterministic simulator and, under Maven, by `PlanConformanceTest`.
- BotNegotiation is native: `negotiation.*` hooks bound to `NegotiationRules` by `NegotiationHooks`, with `NegotiationPlanTest` parity scenarios.
- CustomerFulfilment is native. New IR node `fanOut` (one activity per list item, in parallel, per-item task queue and input, answers stored in item order) and the `item` expression root express a stitch wave whose size is only known at run time. `StitchHooks` binds the `stitch.*` hooks to the foundgine-workflow `StitchSession` (one instance per execution). Plans may now name nested Java types (`CustomerFulfilmentWorkflow.Input`, `StitchSession.StitchedResult`) as input/result. Added 7 `fanOut` and 7 fulfilment conformance vectors and `StitchPlanTest`, which runs the real plan, hooks, library and vocabularies and compares the result with the handwritten loop.
- Handwritten workflows are unchanged and still registered; no generated Temporal code exists yet.

## 3.4.7 — December 9, 2026

### Tests: heartbeat lease test no longer depends on runner speed (C#)
- `MutationRecoveryHeartbeatTests.LeaseIsHeldContinuouslyThroughALongProviderReconciliation` used a 500 ms ownership window with a 100 ms heartbeat, so a stalled CI runner could make the worker assume ownership was lost and leave the record `InProgress`. It now uses a 1.3 s window (1.5 s lease, 200 ms margin) and a 2.5 s reconciliation, still longer than the lease.

### Supply chain: container base images pinned by digest
- Pinned every Dockerfile base image (`dotnet/sdk`, `aspnet`, `runtime`, `maven`, `eclipse-temurin`, `alpine`) to its `sha256` digest, keeping the readable tag. The two enterprise Java Dockerfiles no longer take a `JAVA_VERSION` build argument; their Java version is fixed in the `FROM` lines. Dependabot's existing `docker` entries keep the digests current.

### Samples: Advanced Supply Chain schema parity (Java)
- Added Flyway V3 (`V3__add_warehouse_and_product_indexes.sql`) creating `ix_warehouses_business_unit_id` and `ix_products_category`, so the Java physical schema carries the Warehouse `BusinessUnitId` and Product `Category` indexes that the shared C# Advanced configuration declares. V1 and V2 remain unchanged.
- The Postgres 16 schema integration test now compares the generated schema with V1 + V2 + V3 (the inventory rename and the new indexes), and the schema model parity test expects eight explicit indexes.

### Tests: deterministic lock ordering in Postgres transfer concurrency tests (Java)
- `PostgresTransferFundsConcurrencyParityTest`: the owner, frozen, tenant and delete visibility tests no longer queue a writer and the transfer behind a shared blocker lock and rely on sleeps. PostgreSQL does not guarantee that a queued writer wakes before a transfer that is waiting on a different row, so the transfer could lock the changed row first and succeed. The writer now holds its row lock before the transfer starts; the test polls `pg_stat_activity` until the transfer is blocked, then commits the writer. Remaining sleeps in the class were replaced with the same polling.

### Samples: YAML-only Advanced Supply Chain (C# and Java)
- Added `Foundgine.SupplyChain.Advanced.Yaml` and `foundgine-supply-chain-advanced-yaml`: the Advanced domain (17 models, relationships, aliases, DB bindings, operations, read security) declared entirely in YAML, with a thin host in each language. Both hosts compile one shared YAML contract. The existing Advanced samples are unchanged.

### YAML configuration: split files and database assets (C# and Java)
- A root file can `include:` other files (`CompileFile`/`compileFile`, `CompileEmbedded`, `compileResource`). Include paths are relative, may not leave the folder, and each file may be included once.
- Added optional `assets:` (database `id`, `kind`, `connectionStringRef`). When declared, every `connectionRef` must name an asset.
- A relationship may target a versioned model when every version has the join property with the same type.
- Split the Advanced Supply Chain contract into one file per database and per model version.
- Added a Redis service to both Advanced sample Compose files. The sample applications do not use it yet.

### YAML configuration: bounded, independently authorized stitching (C# and Java)
- Added `FoundgineYamlHttpApiSource`: read-only GET adapter for a declared API domain (HTTPS required except loopback, no redirects, fail-closed on non-2xx, percent-encoded templates, host-supplied JSON decoding and credentials).
- Added `FoundgineYamlStitchedExecutor` in both SDKs to execute parent and child segments through their own executors and stitch results along a declared relationship.
- Require a host-owned security context for the parent segment and an independent child security context with a distinct warrant identity.
- Bound distinct join keys with a configurable positive limit (default 10,000); fail closed before child execution when the limit is exceeded.
- Pass an immutable join-key snapshot to the child request factory (`FrozenSet` in .NET; immutable `Set` in Java).
- Added matching C# and Java tests for missing parent security context, join-key limit enforcement and invalid limit configuration.
- Updated the public landing page, architecture reference, capability wiki, MkDocs navigation and LLM indexes to explain the YAML-driven architecture and its security/verification boundaries.

### YAML capability pipeline verification
- Added a dedicated GitHub Actions workflow for the shared YAML v1 contract and C#/Java runtime test suites, including manual dispatch.
- Added Windows PowerShell and Linux/WSL/macOS entry points under `tools/yaml-pipeline/` for a single local test run.
- Added fixture-manifest, YAML duplicate-key, Draft 2020-12 schema and stitching-fixture preflight checks, plus report verification that fails when an expected test class does not execute.
- Corrected four semantic-invalid fixtures so their HTTP extension declarations satisfy the structural schema and reach the intended semantic-validation failure.
- Documented pipeline stages, evidence artifacts and the remaining real-engine/real-provider integration boundary.

### YAML-first Advanced and Enterprise samples
- Migrated the C# and Java Advanced Supply Chain samples so `supply-chain.yaml` owns weighted entity and relationship aliases, direct semantic relationships, explicit source/target join-key properties, Product v1/v2 aliases and provider-neutral DB source declarations. Both hosts compile the selected YAML model, compose the semantic overlay and register the compiled Core `IntegrationMetadata` in the existing metadata registry.
- Added weighted entity/relationship alias support to the YAML v1 semantic contract, preserving existing alias evidence scores; added `semantic: false` integration-only properties so join keys remain in `IntegrationMetadata` without replacing host-discovered semantic field capabilities; and added host CLR identity-type bindings to the C# YAML semantic-model compiler so domain value-object keys (for example `ProductId`) retain their actual CLR identity while using the shared language-neutral YAML scalar contract.
- Migrated the enterprise CRM and ERP semantic topology into separate bounded-context YAML files. CRM uses `crm.yaml`; ERP uses `erp.yaml`. Each host compiles its own semantic overlay and registers its DB source plan and relationship join keys as Core `IntegrationMetadata` in its existing metadata pipeline. The enterprise Temporal workflow projection reuses the canonical Supply Chain YAML resource rather than maintaining a third semantic topology copy.
- Kept Fluent/host configuration authoritative for dimensions, event declarations, field aliases, constraints, capabilities, tenant/role authorization, EF Core/JPA physical mappings, database constraints, transactions, Keycloak identity and Temporal orchestration. Authorization compilers now validate relationship grants against YAML integration metadata; the workflow metadata compiler consumes the composed semantic model and IntegrationMetadata join keys. YAML source descriptors do not create a second persistence or workflow runtime.
- Added parity tests for Advanced Product versions, weighted aliases and semantic relationships, CRM/ERP YAML overlays, integration-only join properties, and sample DB integration plans. Extended the YAML pipeline to run the enterprise workflow compiler checks and generated-metadata drift check, with preflight schema validation and join-key reference checks across the Advanced Supply Chain, CRM and ERP YAML contracts.
- Corrected the Advanced sample layout so `src/samples/supply-chain/definitions/supply-chain/advanced.yaml` is the single canonical contract. C# embeds it directly; Java Maven maps the same file into `/foundgine/supply-chain.yaml` instead of carrying a second copy. The pipeline rejects duplicate Java YAML and verifies all 17 C# and Java persistence table mappings against that file.
- Aligned the Java Advanced fluent model with the C# field aliases, Product category capabilities, warehouse claim scopes and persistence indexes. Added Flyway V2 to rename the existing `inventory_lots` table to the shared contract's `inventory` source without rewriting the already-published V1 migration.
- Removed the duplicated enterprise Supply Chain domain, authorization, model and per-entity configuration source tree. The Temporal metadata generator and workflow compiler checks now reference the canonical Advanced C# sample project directly.
- Corrected the Advanced C# generated-facade boundary: relationships declared only in runtime YAML are resolved with `SupplyChainSemanticModel.Relationship(entity, name)` rather than generated `SupplierReference` members. Updated MCP policy probes, tests and documentation so the source generator is not expected to inspect runtime YAML files.

## 3.4.6 — December 9, 2026

### Claim formats declared in the authorization configuration (C#)

- `ClaimScope<T>(claim, member, maxValues = 64)`: the format of the claim now follows from the member. `int` and `long` members take positive numbers, `Guid` members take GUIDs, `string` members take non-empty text, as a comma-separated list of at most `maxValues` values. A member of any other type is rejected when the model is built. Numeric scope values are always positive (zero and negatives are rejected).
- `RequiresEvidenceFormat(claim, pattern = null, minLength = 1, maxLength = 1024)` on a capability: the pattern (matched against the whole value, anchor it yourself) and length range of an evidence claim. All arguments are positional constants so the generator can mirror them. The pattern is checked when the model is built.
- New `FoundgineAuthorizationModel.ValidateClaim(claim, value)` returns a `ClaimCheck` (valid, reason, parsed value: `int[]`, `long[]`, `Guid[]` or `string[]` for a scope claim), or null when the model does not act on the claim.
- Enforcement uses the same formats, so they cannot drift from validation: a scope claim on the principal that is malformed or has too many values now denies every row (before it was compared as text), and evidence whose value does not match the declared format no longer supplies the named operation.
- IR: `AuthorizationEvidenceIr` gains optional `Pattern`, `MinLength` and `MaxLength` (the JSON reader accepts `pattern`, `minLength`, `maxLength`); the schema version is unchanged. The generator parses `RequiresEvidenceFormat` and the third `ClaimScope` argument and rejects named arguments there.
- Supply Chain Advanced sample: the warehouse, reason and change-ticket validators are gone from `SupplyChainClaimSchema`; `ModelClaimValidator` asks the model. The schema keeps the spoofing rules, the `scope` read-only marker, `max_rows` and `not_after` with its expiry horizon. Behaviour changes: the `reason` length is measured on the raw value (before it was trimmed first), and rejection reasons have new wording.
- Java: not changed. Claim scopes, read-only rules and these formats are not in the Java authorization yet.

### Claim schema driven by the generated authorization model (C#)

- New `FoundgineAuthorizationModel.ScopeClaims`, `ReadOnlyClaims` and `EvidenceClaims`: the claim names the model narrows by, makes callers read-only by, and requires as evidence.
- Supply Chain Advanced sample: `SupplyChainClaimSchema` now takes its evidence keys bound by expiry from `EvidenceClaims`, and adds every actor claim name of the model to the reserved identity keys. Before, the reserved list had `tenantid` but the real claim is `tenant_id`, so a client-sent `tenant_id` was only dropped as unrecognized instead of failing the request as spoofing.
- The schema throws at startup when the model uses a scope, read-only or evidence claim it has no validator for, because the claim would otherwise be dropped as unrecognized and the rule that depends on it would silently stop applying.
- Formats and ranges (warehouse id lists, `CHG-####`, expiry horizon) stay in the schema: the model records which claims exist, not their format.
- Sample tests use `nameof(SupplyChainRole.X)` instead of role string literals; the `declaredRole` theory parameter is gone (`role.ToString()`). The separate MCP client project still sends the role name as text.

### Per-role permission metadata (C#)

- New `FoundgineAuthorizationModel.DescribeRole(role)` returns `RolePermissions`: the entities the role has grants on (`Entities`, `ReadableEntities`, `WritableEntities`, `Find`, `Entity`), and per entity `CanRead`, `CanWrite`, `Operations`, `CanReadField`, `CanWriteField`, `CanReadRelationship`, `CanWriteRelationship`, and `Capabilities` (named operations with their evidence claims, maximum authentication age and whether they add a row predicate).
- The generated facade exposes it as `XAuthorization.Permissions(role)`; in the Supply Chain Advanced sample, `SupplyChainAuthorization.Permissions(SupplyChainRole.SupplyChainManager)`.
- Field and relationship answers are computed by the enforcing policy for a caller that holds only the role, so they cannot drift from enforcement. They describe the role's grants, not a caller: claims, row predicates, claim scopes and read-only rules are not applied. Capabilities are listed per declaring grant, not merged.
- Not included: lists of every readable field, because the runtime model does not know an entity's members; ask about a member by name.

### Claim scopes on named operations; ungranted scoped entities (C#)

- Before: a warehouse claim scope or host allow-list narrowed reads only. `GetEntityAccess(entity, Write, name)` for a named operation such as `inventory.reconcile` built its row predicate from the role grants alone, so a caller scoped to warehouse 12 got an unrestricted decision for every warehouse's lots.
- Now: the named-operation decision applies the same claim scope and allow-list as reads (an empty allow-list gives a `false` predicate; no claim and no allow-list leaves the decision as before). Plain, unnamed writes are not changed here: `GetPredicate` still returns no predicate for writes.
- Before: a generated `CreateAuthorizationModel()` threw at startup ("which is not a semantic entity") when an entity had a `ClaimScope` but no role granted anything on it. Now the factory remembers the CLR types the host declared; a scope on such an entity is kept (its claim name stays a valid allow-list name) and narrows nothing, because the entity has no grants. A scope on a type the host never declared still throws.
- Tests: four named-operation cases in `GeneratedAuthorizationFacadeTests` (scoped, empty allow-list, unscoped, scope cannot replace evidence) and `A_claim_scope_on_an_entity_no_role_grants_does_not_fail_the_factory` in `FluentAuthorizationGeneratorTests`.

### Generated authorization and semantic facade (C#)

- `[FoundgineGeneratedFacade]` on a `FoundgineModel` generates `XSemanticModel`, `XAuthorization` and typed entity navigation for relationships declared in the fluent configuration. Relationships declared only in runtime YAML are resolved through the generated semantic model's `Relationship(entityName, relationshipName)` lookup; the compile-time source generator does not inspect YAML files.
- New configuration: `ClaimScope<T>(claim, member)` and `ReadOnlyWhen(claim, value)` (narrowing only), `Property(...).HasConstraint / HasCapabilities / IsRequired`, and `FoundgineModelBuilder.Traversal(...)`.
- Supply Chain Advanced sample: the hand-written `SupplyChainAuthorization` and `SupplyChainSemanticModel` are removed, and Product is configured with `Semantic<Product>` instead of an overlay. Contract fingerprints for v1 and v2 are unchanged.
- Java is not changed. `ClaimScope` and `ReadOnlyWhen` are not part of the authorization IR; the C# generated IR factory applies them on top.
- Verification: Core, Runtime, the generator and the sample's semantic and authorization code were built offline; 62 tests ran through a minimal xunit stand-in, and policy decisions matched the previous implementation.

### Overlays survive scoped registries; key-selector relationship (Java)

- Before: registries that copy a subset of a catalog into a fresh `MetadataRegistry` dropped the fluent overlays, so the scoped contract silently lost aliases, constraints, capability flags and overlay relationships. Affected `FoundgineOrm`'s scoped metadata and the older Supply Chain sample's `SupplyChainSemantics`.
- Now: new `MetadataRegistry.registerScopedSemanticOverlays(IMetadataCatalog source)`, called after the entities and relationships are copied. It keeps an overlay entity only when an entity of the same name is in the copy, a relationship only when its target is also in the copy, and a traversal only when its source and every relationship on its path are kept. The scoped contract therefore never grows beyond the mapped entities. `FoundgineOrm.Builder.build()` and `SupplyChainSemantics.scoped(...)` call it. Registries without overlays are unchanged (the older Supply Chain sample's model declares none, so its contract is unchanged today).
- New `FoundgineSemanticEntityBuilder.relationship(name, from, to, target, cardinality)`: the Java form of C#'s `Relationship<TTarget>(name, fromProperty, toProperty, target, cardinality)`, with method references as key selectors. It checks that both keys have the same type (primitives compare boxed) and rejects a mismatch at build time naming the relationship and both keys; otherwise it declares the same relationship as the three-argument form (same contract fingerprint).
- Docs: `Semantic/Configuration/README.md` gains a "Semantic overlay (inline)" section with the C# form, a Java subsection with a C#-to-Java table, and a note on registries that copy a subset. The README had no overlay section before, for C# either.
- Tests: `FoundgineScopedOverlayTest` (7) and two key-selector cases in `FoundgineSemanticOverlayTest` (now 13).

### Inline semantic overlay on the fluent model (Java)

- Java core now has the same inline overlay as C#. New on `FoundgineModelRegistrar`: `semanticOverlay(Class<T>, body)`, `semanticOverlay(Class<T>, body, entityName)`, `semanticOverlay(SemanticModelBuilder -> ...)` (several entities at once), and `identityMap(Class<T>, body)` / `identityMap(Class<T>, body, entityName)`. The body is the new typed `FoundgineSemanticEntityBuilder<T>`: `alias`, `aliases`, `identity`, `field` (with capability flags), `fieldAlias`, `fieldAliases`, `constraint` (pattern, range, ...) and `relationship`, all selected with method references on `T`. Entity name follows `toEntity(...)` or the explicit name; field ids follow the model's `hasFieldNaming(...)`, so the overlay merges onto the discovered fields.
- Plumbing: `MetadataRegistry.registerSemanticOverlay` / `semanticOverlays()`, a default-empty `IMetadataCatalog.semanticOverlays()` (existing implementers unaffected), `SemanticModelDiscovery.fromMetadata` applies the overlays first (so they are part of the contract fingerprint), `FoundgineModelCompiler` builds them once names and naming are known and reports their errors with the rest, and `FoundgineModel.buildInto` carries them into an existing registry. Declaring one entity's overlay twice fails with "Semantic overlay for entity 'X' is declared more than once."
- Follow-ups for the two gaps listed here (key-selector `relationship(...)`, overlays in copied registries) are in the next entry.
- Supply Chain Advanced sample (Java): the Product / ProductComponent overlay now lives in the fluent model, like C#. New `model/ProductConfiguration` with `configureProductV1` / `configureProductV2` / `configureProduct(model, version)`; `new SupplyChainFoundgineModel(version)`; `SupplyChainSemanticModel.build(int)` no longer overlays by hand. `ManualSupplyChainSemanticModel` stays as the standalone `SemanticModelBuilder` form. Contract fingerprints are unchanged: v1 `eed9cc3d...`, v2 `644235fd...` before and after.
- Tests: `FoundgineSemanticOverlayTest` (11: the 10 C# cases plus field naming), `FluentProductOverlayTest` (3: fluent and standalone overlays give the same fingerprint for v1 and v2, overlay carried per version, unsupported version rejected).

### Inline semantic overlay on the fluent model (C#)

- New `IdentityMap<T>(e => ...)` overload and `SemanticOverlay<T>(e => ...)` / `SemanticOverlay(overlay => ...)` on `FoundgineModelBuilder`. The body is the typed `SemanticEntityBuilder<T>` (aliases, field aliases, constraints, capabilities, typed relationships). The entity id is derived from the semantic entity name (`ToEntity(...)` honoured, or pass `entityName`), so no ids are needed. The overlay travels with the `MetadataRegistry` (`SemanticOverlays`, also through `BuildInto`) and `FromMetadata()` applies it, so a separate `.Overlay(...)` step is no longer needed. Relationship targets must be entities overlaid in the same model. Models without overlays are unchanged.
- Supply Chain sample: the Product / ProductComponent overlay now lives in their configuration extensions.
- Docs: `docs/SEMANTIC-MODEL-VERSIONING.md` has a worked example of the two Product versions in both advanced samples (API names, host settings, registration), and both advanced READMEs link to it.
- Tests: `FluentSemanticOverlayTests` (10).

### Flaky semantic tests (C#)

- `FoundgineVersionedRuntimeLeaseHeartbeatTests` asserted narrow windows after fixed `Task.Delay`s (for example lease 500 ms, checks at 250 ms and 950 ms), which fail when a loaded runner stalls. They now wait for events (renewal and failure counters, loss token) with a generous upper bound, and use longer leases where only loss itself is under test.
- `Ground_uses_one_retrieval_deadline_across_compact_token_fallback` used a 200 ms budget for a lookup that must finish inside it; the budget is now 1 s.

### Fluent API strict mode (C#)

- New opt-in `model.Strict()` on `FoundgineModelBuilder`. `Build()` then also rejects what lenient mode fills in silently: a mapped model or storage type with no explicit `Semantic<T>` / `Persistence<T>` configuration, a storage key not declared with `HasKey` (the `Id` naming convention is not accepted), a semantic model with no entity map, and a persistence configuration that no map or connection uses. All violations are reported in the same exception as the other build problems, prefixed `Strict:`. Models that do not call `Strict()` behave exactly as before.

### Lease watchdog re-arms when it fires early (C# and Java)

- Before: a hung renewal could leave a lease marked held forever if the watchdog timer fired slightly before the validity window ended (CI: `Hung_renewal_is_covered_by_the_watchdog`; 3 of 200 runs in a standalone harness). Now the watchdog re-arms for the remainder.

### Java core compiles again

- `SemanticModelFingerprint` used `Comparator.<SemanticTraversal>comparing(key, comparator)`, which needs two type arguments. Fixed. New cross-SDK golden test pins one model's fingerprint in both SDKs (`Cross_sdk_golden_fingerprint_is_pinned`, `crossSdkGoldenFingerprint`).

### Recovery workers cover version-scoped mutation engines (C# and Java)

- Before: with version-scoped mutations there is no host-level engine, so `AddFoundgineMutationRecoveryWorker` could not resolve one (it threw when the worker was created), and a worker built on any single engine would have reconciled every version's records with that engine's provider and reconciler, which can abort a mutation that was applied.
- Now: `IMutationRecoveryRouter` (C#) / `MutationRecoveryRouter` (Java) lets `MutationRecoveryWorker` send each record to the engine of the version that wrote it. `FoundgineVersionedMutationRecoveryRouter` routes only to a registered, active version whose current contract fingerprint equals the recorded one, holding the version lease during reconciliation. Unroutable records (retired or unknown version, changed contract, no version) are left unresolved and counted: new `Unroutable` field on the pass result and worker status. The existing single-engine constructors and behaviour are unchanged; the new record fields are trailing and default to 0 in C#.
- Java: positional `PassResult` and `Status` records gained a trailing `unroutable` component (only code that constructs them needs updating).

### Java and C# produce the same contract fingerprint for the same model

- Found while checking versioning-2: the two encoders disagreed on boolean casing, identity signedness, alias order, capability byte, scalar kind names, constraint ordering and decimal text. Java now follows the C# text: unsigned ids (printing and sorting), `True`/`False`, C# scalar kind names, unsigned capability byte, `OrdinalIgnoreCase`-style alias order, numeric constraint ordering. Both SDKs print constraint bounds as plain decimals without trailing zeros.
- Every Java fingerprint changes; C# fingerprints change only for constraint bounds with trailing zeros or more than five decimal places. See `docs/SEMANTIC-MODEL-VERSIONING.md` for the rules and the upgrade note.
- Tests: Java `SemanticModelFingerprintParityTest` (+1, and the pinned value moved to `2a9b2114...`, derived independently with a script that first reproduced the old pin), C# `SemanticModelFingerprintTests` (+1). Neither was run here (no javac/Jackson/.NET).

### Model version labels use one strict ASCII rule (C# and Java)

- Six places validated labels separately (`SemanticModel.WithVersionLabel`, `FoundgineOptions.AddModel`/`ConfigureModelMutations`, `FoundgineModelCatalog`, in each SDK) and each only checked length and control characters. .NET `OrdinalIgnoreCase` and Java `CASE_INSENSITIVE_ORDER` are not guaranteed to fold non-ASCII characters identically (not checked case by case), and labels with `/`, `:` or inner spaces reached lookups, and any key built from a label, unchecked. All six now call one helper, `ModelVersionLabel` (C# `Foundgine.Core.Semantic`, Java `com.foundgine.core.semantic`): 1 to 128 ASCII letters, digits, `.`, `_`, `-`, starting with a letter or digit; leading and trailing spaces are trimmed (U+0020 only).
- Labels containing other characters (spaces inside the label, `/`, `:`, non-ASCII, tabs) are rejected at registration and lookup. Labels are not part of the contract fingerprint, so renaming does not change integrity identities. `v1`, `V1`, `2026-12` and `release_1.2` are unchanged.

### Contract fingerprint includes enum members (C# and Java)

- The semantic contract fingerprint recorded an enum field only as `enum:<Name>`, so adding, removing or renaming an enum member changed what filters and mutations accept without changing `ContractFingerprint`, the integrity identity, plan approvals or ledger scopes. `SemanticType.Enum` (C#) and `SemanticType.EnumType` (Java) now carry the member names (distinct, ordinal order; declaration order does not matter) and the fingerprint encodes them in a self-delimiting form (`enum:<len>:<name>;<count>;<len>:<member>...`), also inside arrays.
- The `SemanticType.Enum(string)` / `EnumType(String)` constructors are replaced by `(name, members)`; `FromClrType` / `fromClass` fill the members. Models with enum fields get a new fingerprint, so approvals, pinned attestation fingerprints and idempotency ledger scopes derived from the old value stop matching: issue new approvals and update pinned values after upgrading. Models without enum fields are unchanged.
- Known and not changed: the C# and Java fingerprints of the same model are not equal today (for example C# writes booleans as `True`/`False`, Java as `true`/`false`; identities are `ulong` in C# but printed and sorted as signed `long` in Java). Each SDK is self-consistent; nothing in the docs promises cross-SDK equality.

### Java security gate: four sample security tests now run in dedicated jobs

- `java-security-penetration-gate` failed with "Security test file was never executed by any job" for `AuthorizationPolicyParityTest`, `SensitiveFieldAuthorizationParityTest`, `GraphSecurityBoundaryParityTest` and `OpenIntentMutationSecurityParityTest` (Advanced sample). They are now listed in the `-Dtest` and "verify executed" lists of `java-security-penetration` (authorization pair) and `java-security-adversarial` (graph and open-intent mutation pair), and excluded from the catch-all `java-postgres-e2e` job like every other named security class.

### Repomix workflow opens a pull request instead of pushing to main

- `.github/workflows/repomix.yml` no longer pushes to the protected `main` branch. It rebuilds the fixed branch `automation/repomix` from main, force-pushes it, opens (or reuses) one pull request and enables squash auto-merge with the `gh` CLI. If the bundles are already current it closes a stale PR instead. Needs the one-time repository settings listed at the top of the workflow; a `REPOMIX_PR_TOKEN` secret is needed if the ruleset has required status checks, because PRs opened with `GITHUB_TOKEN` do not start other workflows.

### Redis lifecycle coordinator fails closed; automatic version-lease heartbeat (C# and Java)

- `RedisFoundgineVersionLifecycleCoordinator` writes an `initialized` marker on first use. A missing, incomplete or malformed state of an initialized version now fails every operation closed instead of reverting to `ACTIVE`/epoch 1 (which could reopen admission to a retired version). Transitions only move forward, `acquire` no longer rewrites the state and `renew` only accepts `ACTIVE`/`RETIRING`. State names are stored upper-case in both SDKs so they can share a store; legacy mixed-case values are still read. The Lua scripts are identical in C# and Java.
- `FoundgineVersionedRuntimeLease` renews itself in the background when the catalog has a coordinator (interval: one third of the lease duration, configurable through `heartbeatInterval`; zero disables). New `IsHeld`/`isHeld()`, `LostToken`/`lostSignal()`, `LostReason` and `ThrowIfLost()`. The lease is held only inside a local validity window measured from before the renewal call; a refused renewal, an outage longer than the window or a hung renewal call loses it, and loss is final. Explicit `Renew()`/`renew()` still works and still throws coordinator failures.

### Versioned runtime catalog: no remote calls under the lock, coordinator-driven retirement (C# and Java)

- `FoundgineVersionedRuntimeCatalog` no longer calls the lifecycle coordinator while holding its lock. Before, `Get`, `Acquire`, the lifecycle-state reads and `CompleteRetirement` made Redis or PostgreSQL round trips under one process-wide lock, so a slow coordinator stalled every request for every version, including engine cache hits. Lease acquisition now reserves a local in-flight slot, then asks the coordinator to admit it, and frees the slot on failure; a concurrent retirement cannot dispose the engine while an acquisition is pending.
- Retirement is driven by the coordinator. `BeginRetirement` is idempotent on any replica and `CompleteRetirement` takes the epoch from the coordinator's snapshot. Before, a replica that did not itself call `BeginRetirement` failed `CompleteRetirement` ("must enter retirement" or a missing-epoch exception in C#), and a replica could mark a cluster-retired version as Retiring locally. A replica that finds the cluster already retired now releases its own engine and converges to Retired; a replica with a local in-flight execution still refuses to dispose.
- Releasing a lease is best effort. A coordinator failure in `Dispose()`/`close()` is swallowed (it used to propagate and could mask the result of a request) and the lease expires on the coordinator's clock. New optional `onLeaseReleaseFailure` callback (C# constructor parameter; Java five-argument constructor) reports these failures.
- Behaviour change: with a coordinator, `Acquire` on a retiring version now fails with the coordinator's message ("Version 'v1' is Retiring and cannot admit executions.") instead of the catalog's. The exception type is unchanged.

### Container image pinning and Dependabot (OpenSSF Scorecard: Pinned-Dependencies)

- Added `tools/ci/pin_docker_images.py`. It rewrites every `FROM image:tag` in the Dockerfiles and every compose `image:` to `image:tag@sha256:<digest>` (idempotent; skips `scratch` and build-stage references). Run it once with network access and `crane` or Docker buildx, commit the result, and use `--check` in CI to fail on any unpinned image. Until it has been run, the Scorecard Pinned-Dependencies alerts for the Dockerfiles stay open.
- Dependabot: the `docker` and `docker-compose` ecosystems now ignore major-version bumps for the .NET, PostgreSQL, pgvector, Redis, Temurin, Maven and Keycloak images, and group their remaining updates into one weekly PR. Majors are upgraded by hand together with the framework, JDK or database version the code is tested against. This stops the `dotnet/sdk` 10.0 to 11.0 and `postgres` 17 to 19 PRs, which cannot pass CI (the 11.0 images cannot run the `net10.0` projects).
- The Java samples' compose files (`foundgine-comparison`, `foundgine-supply-chain`, `foundgine-supply-chain-advanced`) move back from `postgres:19` to `postgres:17`, the version the Java CI and the parity validator use.

### Telemetry samples and dependency security

- Security: the OpenTelemetry packages used by the samples are now 1.21.0. 1.12.0 pulled in `OpenTelemetry.Api` below 1.15.3, which is affected by GHSA-g94r-2vxg-569j (memory amplification when parsing oversized baggage, B3 and Jaeger propagation headers; moderate, patched in 1.15.3).
- The `Foundgine.SupplyChain` and `Foundgine.SupplyChain.Advanced` MCP samples subscribe to the `Foundgine.Runtime` source and meter again (OTLP export when `OTEL_EXPORTER_OTLP_ENDPOINT` is set); `Temporal.Worker` moved to the same versions.
- CI: the sample container images use the .NET 10 SDK and runtime to match the `net10.0` projects. The `11.0` images could not run them, so the MCP host never became ready for the live fuzz job.
- Tests: `RuntimeTelemetryTests` no longer skips the async-failure test and isolates its measurements per operation; the inline `Connection` test declares its relationship and asserts on relationships.

### Background recovery worker (C# and Java)

- Added `MutationRecoveryLeaseHeartbeat` and `MutationRecoveryLeaseOptions` (duration 2 min, heartbeat interval duration/3, safety margin, retry delay). Ownership ends locally when renewals fail or hang past `duration - safetyMargin`, even if the ledger is unreachable. A worker that loses ownership returns `InProgress` with a distinct detail text, cancels the provider call, discards a late verdict and neither settles nor appends the audit-repair event. Lease release is best effort.
- Added the provider-independent `MutationRecoveryWorker` and `MutationRecoveryWorkerOptions` (poll interval 30 s, batch 50, concurrency 4, scan limit 1000, jittered waits, exponential backoff for failed passes and for records the provider keeps answering "unknown" for). A failing record or an unreachable ledger never stops the loop. Deferred records cannot starve newer ones. Any number of replicas can run it: the per-execution distributed lease decides who reconciles.
- C#: `AddFoundgineMutationRecoveryWorker()` (Providers) registers a hosted service that stops cleanly with the host. Java: `MutationRecoveryWorker.create(mutations, options)` returns a worker to `start()` and `close()`.
- `FoundgineOptions` (both SDKs) gained `MutationRecoveryLease`/`mutationRecoveryLease` for the lease timing; the engine constructors accept it. The worker is scoped to the host-level mutation engine; per-version engines are not yet covered.
- Added Java `PostgresMutationRecoveryOwnershipTest` (opt-in, `FOUNDGINE_POSTGRES_JDBC_URL`): against a real PostgreSQL it shows the heartbeat holding one lease epoch through a provider call 2.7x the lease while a rival replica keeps trying to acquire; a lease taken over in the database stops the provider call and nothing settles; an expired lease is refused by the SQL fence even when the provider ignores the interrupt; and two replicas running the worker concurrently never reconcile one record at the same time (each record consulted exactly once). Run against PostgreSQL 16.15 in the authoring sandbox. The C# equivalent against PostgreSQL is not written yet.

- Added failure-injection coverage for recovery ownership. Java `PostgresMutationRecoveryFailureInjectionTest` (opt-in, `FOUNDGINE_POSTGRES_JDBC_URL`, deletes the ledger table, refuses databases whose name does not look like a test database) runs against a real PostgreSQL: a database outage during the provider call ends ownership and a later owner settles at a higher epoch; a replica that dies holding the lease blocks others only until it expires; four replicas with a flaky provider settle 40 records with exactly one fenced settling update each; closing a worker mid-reconciliation stops the provider call and releases the lease; the background loop survives an outage and resumes. C# `MutationRecoveryFailureInjectionTests` covers the same scenarios against an in-memory ledger with the same per-request fence.
- Fixed: Java `MutationRecoveryWorker` consumed the shutdown interrupt, so `close()` waited for in-flight provider calls to finish instead of stopping them and releasing their leases. In-flight reconciliations are now cancelled on interrupt. The C# worker was not affected: cancellation reaches the provider call through the token and the lease is released with `CancellationToken.None`.
- CI: the Java Postgres recovery tests were skipping in CI because no job set `FOUNDGINE_POSTGRES_JDBC_URL`. A dedicated `java-recovery-postgres` job now runs them on their own PostgreSQL and fails if any is skipped; the job is part of `java-security-penetration-gate`.

### Redis mutation ledger and recovery leases (C# and Java)

- Added `RedisMutationExecutionLedger` (Java `com.foundgine.providers.recovery.redis`, C# `Foundgine.Providers.Redis`), an `IMutationExecutionLedger` and `IMutationRecoveryLeaseStore` on a Redis-protocol server. One Lua script per operation: unique create, version compare-and-set, oldest-first unresolved scan, and a lease fence that checks record version, request match, owner, epoch and expiry on the server's clock in the same script as the write. Key layout and scripts are identical in both SDKs. It reuses the existing Redis script backends (Lettuce, StackExchange.Redis) and the default key prefix carries a hash tag so it is valid on Redis Cluster.
- **Durability caveat:** the ledger is only as durable as the Redis deployment (asynchronous failover or a restart without AOF `appendfsync always` can lose an acknowledged intent or lease epoch). See `docs/REDIS-LEDGER.md`; PostgreSQL remains the recommended ledger where that matters.

### PostgreSQL distributed mutation ledger and recovery (C# and Java)

- Added `IMutationRecoveryLeaseStore` and a durable PostgreSQL recovery-lease table keyed by mutation request ID. Atomic acquisition uses PostgreSQL time, exclusive owner identity, and a monotonically increasing per-request fencing epoch. Release expires the row without deleting its epoch, so a later owner cannot reset the fence. Lease renewal and takeover are conditional on the current owner/epoch and an unexpired lease.
- `MutationRecovery` now acquires recovery ownership before reconciling PostgreSQL-backed records, keeps the lease alive with a continuous heartbeat for the whole reconciliation (including the provider call), and settles records only through a single SQL compare-and-set that verifies the current owner, epoch, and database-authoritative lease expiry. A stale worker may finish its read-only provider query, but cannot commit a decision after ownership expires or transfers. Existing in-memory/file ledgers retain their single-process compatibility path; they do not provide cluster-wide recovery exclusion.
- Added C# and Java PostgreSQL integration coverage for exclusive ownership across two ledger instances, monotonic epoch takeover, and rejection of stale-worker updates. Tests are opt-in/Testcontainers-based and were not executed here. Reconciliation is kept owned by a background lease heartbeat; a worker that loses ownership stops its provider call, discards any late verdict and does not settle.

- Added `PostgresMutationExecutionLedger` and schema migrators to the Providers artifact in both SDKs. The shared table stores the canonical payload-free mutation record, a unique hashed idempotency identity, request ID, record version, state, start time, and audit acknowledgement. Create is unique-key atomic; updates use optimistic compare-and-set; unresolved sweeps are indexed and ordered oldest-first.
- Added opt-in PostgreSQL integration tests for two ledger instances sharing one database, duplicate create, CAS update, request lookup, and unresolved `IN_DOUBT` discovery. Tests require a configured PostgreSQL service (`FOUNDGINE_POSTGRES_JDBC_URL` in Java; Testcontainers in C#). Not executed in this environment.
- Recovery remains separate from version admission: reconciliation can inspect old `STARTED`/`IN_DOUBT` records while a semantic version is retiring, provided the original provider/reconciler dependencies are retained. It does not re-dispatch mutations.
- Added explicit `semanticVersion` and `contractFingerprint` to versioned mutation ledger records and the scoped lookup API in both SDKs. The canonical identity is a length-prefixed encoding of `(tenant, subject, semanticVersion, contractFingerprint, idempotencyKey)`, so identical caller keys can create independent records across semantic releases and contract revisions without delimiter ambiguity. The PostgreSQL provider hashes the full identity; in-memory and file ledgers use the same identity function. Recovery sweep and operator resolution retain the record's scope.
- Preserved compatibility: unversioned records keep the original identity encoding and JSON serialization omits the new fields, so existing PostgreSQL identity hashes and v1 JSONL fixtures remain readable and byte-for-byte round-trippable. Custom ledger implementations that have not implemented scoped lookup reject versioned lookup rather than falling back to an unscoped record.
- Added C# and Java conformance tests proving that the same idempotency key can coexist in `v1` and `v2`, that contract fingerprints isolate records within a release, and that the new scope survives JSON round-trip.

### EF Core and JPA PostgreSQL mutation fencing (C# and Java)

- Extended the provider-neutral ORM mutation-source contract with a transaction-bound version-fence validation hook. The shared ORM executor invokes it after beginning or joining the batch transaction and before the first operation; sources without an implementation retain fail-closed behavior.
- The lease-issued execution context now carries its opaque lease ID as well as the version and fencing epoch. SQL and ORM PostgreSQL mutation paths lock the lifecycle row and then the specific lease row, checking `ACTIVE`, epoch equality, lease identity, and database-authoritative non-expiry before any writes. The lease-row check closes the gap where an old context could otherwise remain usable after its individual lease expired while the version itself stayed active.
- C# `EfCoreMutationSource` validates through the active `DbContext` connection/transaction and requires the Npgsql EF Core provider. Java `JpaOrmMutationSource` validates through the active resource-local JPA transaction. Both retain lifecycle and lease row locks through commit/rollback. Added EF Core non-PostgreSQL fail-closed coverage, JPA partial-fence validation coverage, and execution-context lease-id tests. Live PostgreSQL concurrency tests and full .NET 10 / Java 27 Maven CI remain outstanding.


### Version-fence fail-closed enforcement (C# and Java)

- Generic SQL and ORM mutation execution paths now reject contexts carrying version-fence metadata unless the provider can validate the lifecycle state and epoch under a transaction lock held through commit. This closes an unsafe bypass where a caller could pass a lease-issued execution context to a generic provider that did not enforce it.
- Added regression tests for the Java generic SQL and ORM paths and the C# ORM path. At this checkpoint, sequential SQL and generic ORM sources without a transaction-bound validator rejected fenced contexts. The EF Core and JPA providers subsequently gained the transaction-bound PostgreSQL validation hook documented in the entry above. Full .NET 10 and Java 27/Maven CI remains outstanding.

### Versioned runtime lifecycle (C# and Java)

### Distributed version lifecycle coordination contract (C# and Java)

### Redis distributed version lifecycle provider (C# and Java)

- Added `RedisFoundgineVersionLifecycleCoordinator` in `Foundgine.Providers.Redis` and `foundgine-providers`. Both implementations use atomic Lua scripts and Redis `TIME` for lease expiry, close admission at retirement, allow pre-existing leases to renew with their original lease epoch while draining, and refuse retirement while live leases remain. Unknown configured versions and Redis failures fail closed.
- Each semantic version uses its own SHA-256-derived Redis Cluster hash tag, keeping each script's keys in one slot while allowing independent versions to distribute across slots. Added opt-in live Redis integration tests for cross-instance lease visibility, admission closure, renewal during drain, and retirement after release; added unit tests for unknown versions, fail-closed behavior, and key isolation. Updated provider READMEs.
- **Remaining production boundary:** this coordinates lifecycle metadata; it does not by itself fence a database write. Mutation providers must validate the lease/fencing token at the write boundary. Redis persistence/replication/failover durability remains deployment-dependent. Live Redis tests require `FOUNDGINE_REDIS`; full .NET 10 and Java 27/Maven CI remains outstanding in this environment.

- Added `IFoundgineVersionLifecycleCoordinator` and matching C#/Java snapshots, with atomic contract operations for lease acquisition, renewal, release, retirement admission closure, and completion guarded by the authoritative active-lease count and fencing epoch. Versioned runtime catalogs accept the coordinator optionally; when configured, resolution and lifecycle state checks consult its authoritative state, execution leases carry a fencing epoch, and callers can explicitly renew leases. Existing constructors remain compatible and use local lifecycle behavior.
- Added `InMemoryFoundgineVersionLifecycleCoordinator` in both runtimes as a single-process reference/test implementation. It supports expiring leases, renewal of pre-retirement leases while draining, rejection of new leases after retirement starts, and retirement only after all leases are released or expire. Added C# and Java coordinator tests.
- Updated `docs/VERSIONED-RUNTIME-LIFECYCLE.md` with composition guidance and critical limitations. **Not yet production distributed:** Redis/database coordinator implementations, automatic lease renewal, mutation-boundary fencing enforcement, and cluster-wide resource disposal notifications remain outstanding. The in-memory coordinator must not be used as a multi-replica coordinator.

- Added an explicit `Active` → `Retiring` → `Retired` lifecycle to `IFoundgineVersionedRuntimeCatalog` in both runtimes. `BeginRetirement` closes admission to new engine resolutions; `CompleteRetirement` waits for tracked leases, invokes dependent-resource cleanup, disposes the version-owned engine, and only then marks the release retired. Unknown labels and non-active releases fail closed. Raw `Get`/`get` remains for compatibility but is not tracked; strict draining requires `Acquire`/`acquire`. Optional coordinator-backed leases extend admission and drain accounting across hosts when a shared implementation is supplied. See `docs/VERSIONED-RUNTIME-LIFECYCLE.md`.

### Java: fluent configuration conventions (parity with C#)

- Ported the C# fluent convention defaults to `foundgine-core`. An entity map alone now defines an entity (the model's simple name is the entity name, the storage type's simple name is the table). With no `hasKey`, a mapped storage member named `id` is the primary key, and its column comes first. A relationship with no connection gets its foreign key from member names: a single-valued navigation `n` keeps `n + "Id"` or `<TargetType>Id` on the source, a collection navigation keeps the key on the target, named after the target's navigation back or `<SourceType>Id`, and the principal key is the target's `id`. Nothing is inferred for self-relationships or when the two models are related more than once; those still need an explicit connection, and the error now reads "no connection configured and no foreign key found by convention". **Behaviour change:** a model that used to fail `build()` with "no key declared" or "no connection configured" can now build, so a missing `hasKey` or connection no longer surfaces when the names happen to follow the convention.
- Added `FoundgineEntityMapBuilder.convention(ignore...)` and `FoundgineIdentityEntityMap<T>`. They map every unmapped model member to the same-named, same-typed storage member and throw, listing every problem, for a member with no match or a different type. Java reads the properties of both types by reflection (record components, or public `getX()`/`isX()`), and considers primitives and their boxes, `String`, enums, `BigDecimal`, `BigInteger`, `UUID`, `java.time` types and `java.util.Date`. Unlike C#, there is no strongly typed id struct, so a record wrapping an id is not mapped by convention. Property order for classes follows field declaration order where a field of the same name exists, then name order; records keep component order.
- Added inline registration on `FoundgineModelRegistrar`: `semantic(...)`, `persistence(...)`, `connection(...)`, `identityMap(Class)` and `identityMaps(Class...)`.
- Tests: `FoundgineConventionDefaultsTest` ports `FluentConventionDefaultsTests`, `FluentRegistrationHelperTests` and `FluentConventionMapTests`, and adds two Java-only cases (records with relationships declared by name, and no inference for self-relationships or models related twice). `FoundgineModelConfigurationTest.missingConnectionAndMissingKeyAreReportedTogether` now leaves `id` out of the customer map, because with `id` mapped neither error occurs any more.

### Supply-chain hardening (OpenSSF Scorecard: Pinned-Dependencies)

- Pinned `pip install build twine` and `packaging` to exact versions in `python-build.yml`; `npm install --global npm@latest` to `npm@12.2.3` in the TypeScript and WASM publish jobs; removed the `npm install` fallback in `typescript-build.yml` (the job now always runs `npm ci`).
- Added `docker` and `docker-compose` ecosystems to `.github/dependabot.yml` and `tools/pin-docker-digests.ps1`, which pins Dockerfile `FROM`, `docker pull` and compose images to `@sha256` digests.
- `tools/foundgine-perf/readiness/prepare-e2e.sh` copies `~/.m2/repository/io/foundgine` (was `io/github/cristianbarragan`).

### Agent benchmarks

- Rebuilt the Run 1, 2, 3, 4, 5 and 5b aggregates under `docs-site/assets/agent-benchmark/` from the 5 Dec 2026 artifacts with the `build-run*-aggregate.ps1` scripts.
- Added `scripts/build-token-summary.py` and `docs-site/assets/agent-benchmark/token-summary.json`: per-run tool calls and estimated agent-facing context tokens per logical operation, conventional versus Foundgine. Estimates only (chars/4, replay mode), no dollar figure.
- Benchmark page: new "Where do the tokens go: the agent or the service?" section. It reports the runs where Foundgine reduces agent context (Runs 1-4, 4-87% less depending on tier) and the runs where it does not (Runs 5 and 5b carry more estimated context per operation).
- Homepage AI-agents section and wiki: new wiki page `agent-token-economics.md`, linked from the wiki index, nav, `agents-mcp.md` and `why-foundgine.md`.
- Corrected the stale Run 5 README snapshot (was 10.95x at batch size 64; the 5 December artifacts show 1.99x at batch size 8 for 10 customers, concurrency 64).

## 3.4.5 — December 6, 2026

### Samples conversion

- C# `SupplyChain.Performance/Foundgine.SupplyChain.BenchmarkApi`: replaced `WarrantSemanticAuthorizationPolicy` with fluent authorization (`SupplyChainBenchmarkModel`). **Behaviour change:** the policy was allow-all apart from the SalesOrder rule; it is now deny-by-default and grants exactly the entities and operations in `Foundgine:Keycloak:RoleGrants`, so a role whose appsettings grants are widened must also be widened in the model. The customer row rule still fails closed on a missing or non-numeric `customer_id`. `SupplyChainModel` is no longer sealed and `SupplyChainActor` has an optional `CustomerId`. Tests in `SupplyChainWarrantAuthorizationTests` were rewritten for the new policy and cover missing, empty and malformed claims and deny-by-default. A first CI run exposed two defects in this change, fixed in checkpoint 7: `.Create<SalesOrderLine>().Read<SalesOrderLine>()` threw because the builder rejects a Read after an operation grant on the same entity (declare Read first), and the rewritten test lacked `using Foundgine.Runtime.Authorization`. Added `Benchmark_model_builds_and_declares_the_keycloak_roles`.

- Java `foundgine-supply-chain`: `SupplyChainSemantics` reads the fluent model; deleted the unused attribute domain `SupplyChainDomain.java`.

### Java: authorization moved from Core to Runtime

- Java now matches the C# split. The fluent authorization builders, `FoundgineAuthorizationModel`, `AuthorizationIdentity`, the generated-declaration IR (`generation` package), `ConfiguredSemanticAuthorizationPolicy`, `AllowAllSemanticAuthorizationPolicy`, `SemanticAuthorizer`, capability discovery/composition and the contract validator, `SecurityWarrantAuthorization`, `SecurityCapabilityComposition`, `SemanticCapabilityContractDiscovery` and `SemanticExecutionAuthorizationRevalidator` moved from `foundgine-core` to `foundgine-runtime` (`com.foundgine.runtime.authorization`, `.authorization.generation`, `.capabilities`, `.security`, `.security.warrants`). Core keeps the structural model, the policy interfaces and results, and the warrant primitives. Imports change, and because Java has no extension methods the fluent entry points are now static: `model.authorization(User.class)` becomes `FoundgineAuthorization.authorization(model, User.class)` and `new MyModel().buildAuthorization()` becomes `FoundgineAuthorization.buildAuthorization(new MyModel())`.
- Core gains a small extension slot for layers above it: `FoundgineConfigurationContext.feature/setFeature/addValidator`, `semanticEntityNames()` and `relationships(Class)`, plus public `FoundgineModel.collect()` and `FoundgineModelRegistrar.context()`. `FoundgineModel.build()` still validates authorization declarations, through a registered validator. `PropertyReflection`, `MemberRef` and the rule-evaluation methods of `SemanticAuthorizationConfiguration` are now public.
- The Java AOT processor reads the actor type from the last argument of `FoundgineAuthorization.authorization(model, Actor.class)`; generated code and `foundgine-aot-generator` depend on `foundgine-runtime`. 29 core tests that exercise the moved classes now live in `foundgine-runtime`.
- Java warrant implementations moved from `foundgine-core` to `foundgine-runtime` (`com.foundgine.runtime.security.warrants`), matching the C# split. Moved: `SecurityWarrantSigner`, `SecurityWarrantVerifier`, `SecurityWarrantAttenuator`, `SecurityWarrantCrypto`, `SecurityWarrantDelegationChainValidator`, `SecurityWarrantExecutionTrust`, `SecurityWarrantDelegationTrust`, `SecurityWarrantTrustTransition`, `SecurityWarrantDelegationTrustTransition`, `SecurityWarrantDelegationStateMachine`, the replay, revocation, compromise and concurrency guards, and the stores `MemorySecurityWarrantReplayStore`, `MemorySecurityWarrantRevocationStore`, `MemorySecurityWarrantDelegationCompromiseStore`, `MemorySecurityWarrantDelegationConcurrencyStore`, `MemorySecurityWarrantDelegationTrustStateStore` and `FileSecurityWarrantReplayStore`. Core keeps the warrant records, the canonicalizer, the constraint and grant types, and the store and resolver interfaces. Imports change, and `foundgine-core` alone can no longer sign or verify warrants or provide replay and revocation stores; depend on `foundgine-runtime`. 11 core tests that exercise the moved classes now live in `foundgine-runtime`; `WarrantReplayStoreRetentionTest` is in the runtime package because `MemorySecurityWarrantReplayStore.RETENTION_GRACE` is package-private (`internal` in C#).
- Fixed the Java authorization validator rejecting valid relationship grants. A grant declared from a property reference (`relationshipRead(Product.class, Product::category)`) is stored under its semantic name (`Category`), but the validator compared it with the raw navigation name (`category`), so it reported "not declared by the semantic model" for any relationship declared through `hasRelationship(...)`. It now normalizes the navigation name the same way the field-selection check does; named relationships are unchanged. `FoundgineAuthorizationConfigurationTest` now declares the `Product` to `Category` relationship it grants (Java does not discover relationships from the type the way C# does).
- Fixed the Java authorization validator rejecting relationship grants named for a relationship declared by string (`hasMany("inventory", ...)` plus `relationshipRead(Warehouse.class, "inventory")`). The earlier normalization compared grants only with the capitalized navigation name (`Inventory`), so 24 grants in `foundgine-sample-supply-chain-advanced` failed model build and 151 tests errored with `NoClassDefFoundError`/`IllegalStateException`. An unnamed relationship now matches a grant spelled as the navigation or as its semantic (capitalized) name; an explicitly named relationship still matches only its name.

### Authorization authoring (capability conditions)

- Added `Capability<TEntity>(name, c => c.When(...).ValidFor(...).RequiresEvidence(...))` to the C# fluent role builder: a capability-specific row predicate, a lifetime since authentication and required evidence claims. All checks fail closed. See `CHECKPOINT-11.4-CONDITIONAL-CAPABILITY-STATUS.md`.
- Authorization IR schema version adds `capabilityConditions` (predicate, lifetime in seconds, evidence). The reader, validation, narrowing overlays and `FromGeneratedDeclaration` support it; `CurrentSchemaVersion` (what the generator emits) stays 2. Added `CapabilityConditionIrTests`.
- The C# AOT generator now extracts `Capability(name, c => c.When(...).ValidFor(...).RequiresEvidence(...))` and emits schema version when a declaration uses conditions (2 otherwise). Unsupported shapes throw. Added `FluentCapabilityConditionGeneratorTests`.
- `FoundgineAuthorizationModel.CreatePolicy` takes an optional `TimeProvider`.
- Java runtime parity: `capability(entity, name, c -> c.whenEquals(...).validFor(...).requiresEvidence(...))`, `createPolicy(accessor, clock)` and an optional `multiValuedClaims` map on `AuthorizationIdentity`. The Java AOT processor extracts the supported conditioned `capability(...)` form and emits schema version when conditions are used.
- Java IR schema version carries field selections; schema version carries capability conditions and includes schema selections. `FoundgineAuthorizationModel.fromGeneratedDeclaration` validates selected members and enforces selections for reads and writes. The Java AOT processor extracts supported `fields(..., f -> f.excludeAll().include(...))` chains, emits version only when a selection is used (or version when capability conditions are also present), and rejects unsupported lambda shapes rather than dropping restrictions. Added generated-declaration runtime and processor parity tests.
- Fixed the Java `ShopModel` test fixture, which never declared `Customer.Export`, so `named_capability_preserves_the_entity_row_predicate` could not pass.
- Kept the processor copy packaged in `foundgine-providers` synchronized with `foundgine-aot-generator`; both modules now carry the same field-selection and conditioned-capability extraction behavior and parity tests. The provider copy remains because it is the processor shipped with the published providers artifact; it must stay byte-for-byte synchronized with the generator-module copy.

### Authorization authoring

- Added fluent entity mutation grants (`Create`/`Update`/`Delete` in C#, `create`/`update`/`delete` in Java), field read/write grants, relationship read/write grants, and named capability declarations to the runtime fluent role builders. These additions compose into an entity's existing role grant and do not implicitly grant query-root read access.
- Java AOT extraction now rejects these declarations explicitly instead of silently dropping them. Full C#/Java AOT extraction, fluent overlay authoring, provenance-rich conflict diagnostics, and generated IR parity;

### CI

- Java: `java-build` now only builds. `java-postgres-e2e` runs every test not already run by a penetration job, and `java-security-penetration-gate` runs the skip guard over all reports.
- .NET: removed `security-full-sweep`, which ran every test project a second time. Test jobs now start the services they need and upload reports, and `security-penetration-gate` runs the skip guard over all of them. Added a 5 minute hang timeout.

### Security process

- Expanded `SECURITY.md` (handler, response targets, scope, good-faith research) and added `docs/security/` (response process, access, dependencies, milestones, audit readiness).
- Added `security.txt`, `CODEOWNERS`, OpenSSF Scorecard and Java SBOM workflows, and Dependabot coverage for Maven, npm, pip and Cargo.

## 3.4.4 — December 3, 2026

### Verification

- 3 December 2026, exit 139: reproduced in a sandbox with the seeder's `SeedPlan` code extracted into a standalone .NET 10 program (1 customer, default seed, run as process 1: unhandled `InvalidOperationException`, exit 139). After the fix, 1, 10, 999 and 1,000 customers produce a plan.

### Fixed

- CI performance smoke (Hot Chocolate + EF Core): the `database` container exited with code 139. The seeded fixture added on 2 December rejected fewer than 1,000 customers, and the smoke test seeds 1; an unhandled .NET exception in a container's first process ends as exit 139. Fixtures below 1,000 customers now use the uniform shape and log that the seed is ignored. This also restores the 10 and 100 customer tiers of the agent benchmark scripts. Fixtures of 1,000 customers or more are unchanged.
- CI performance smoke: the load generator step ran a compose service named `loader`, which no longer exists. It now runs `loader-hotchocolate`.
- CI performance smoke: container status and logs are printed when the step fails, before the containers are removed. Regression checks: `test_performance_smoke_contract.py`.
- The technical overview's idempotency section now describes the implemented execution ledger.

- CoffeeBeanery load generator: Docker CPU and memory were zero in every report. The `docker stats` format was written as `{{.CPUPerc}}` inside a C# interpolated string, which collapses to the invalid template `{.CPUPerc}`, and the resulting failure was swallowed as "no sample". The template is now passed literally through `ArgumentList`, memory units (kB/MB/GB and KiB/MiB/GiB) are parsed strictly, and a phase with no samples prints a warning with the first error instead of reporting zeros.

### Changed

- Removed the "SupplyChain ORM comparison (preliminary C# results)" section from `docs-site/performance/`, and deleted `docs/performance/SUPPLYCHAIN-CSHARP-PRELIMINARY-RESULTS.md` and the older `docs/performance/SUPPLYCHAIN-ARMS.md`. The run measured an earlier build, was a single unreplicated read scenario, and did not meet the claim-grade bar (five sessions, a recorded equivalence gate, resource telemetry, Java results), so it no longer describes the current code. The current arms contract is `tools/foundgine-perf/docs/SUPPLYCHAIN-ARMS.md`. Add performance claims to the site only from a new claim-grade run.

### Added

- Technical overview: new sections for what is new in 3.4.4, convention mapping and optional child rows, the mutation ledger, open-intent adapters, filter and ordering authorization, the result cache, cross-replica invalidation and batching, CI security gates, and cache and scale-out evidence.
- SQL providers (C# and Java): opt-in `SqlCompilerOptions.OptionalChildRelationships` compiles child relationships as `LEFT JOIN` and writes each child's authorization predicate into its own `ON` clause, so a parent without visible children is returned with an empty child list instead of being dropped. The default is unchanged (`INNER JOIN`). A C# test covers the join and row counts; the Java side has no new test. Cursor pagination ordered by a child-relationship field can meet NULLs under this option.
- Batched result-cache reads and writes, with C# and Java parity. C# `IAsyncResultCache`, `ResultCacheLookup`, `ResultCacheEntry`, `ResultCacheBatchExtensions`, `ResultCachePrefetcher` and `ResultCachePrefetch` now have Java counterparts in `com.foundgine.runtime.execution` (`CompletableFuture` in place of `Task`; no cancellation parameter). Java `PropagatingResultCache` implements the batch surface with the C# failure policy (all misses and `UNAVAILABLE_GENERATION` when the backend fails or is suspect, zero stored, nothing thrown). Java `RedisResultCache` gains the same two Lua scripts as C#: 100 keys per call, concurrent chunks, oldest generation reported. New Java `AsyncRedisScriptBackend` and `LettuceAsyncScriptBackend`; both Lettuce backends now run scripts by `EVALSHA` and fall back to `EVAL` on `NOSCRIPT`, as the C# `StackExchangeScriptBackend` already did. Tests added on both sides. The engine does not call the batch surface; the C# CoffeeBeanery benchmark API is the only user. See `docs/RESULT-CACHE.md`.
- CoffeeBeanery: `run-scale-test.ps1` runs a local scale-out experiment (N API replicas behind nginx, process-local vs Redis-shared result cache, host-side Docker CPU/memory sampling, scaling-efficiency summary). First full run on 3 December 2026 (1, 2, 4 and 8 replicas, concurrency 32 and 128, batch 1 to 500, 80 cells, 0 errors): the shared result cache was faster in 5 of 40 local/shared pairs and slower in 35 (median ratio 0.67), with near-identical hit rates. One repeat per cell on one host, summary re-entered from the console; its output is a one-machine relative comparison, not a capacity or autoscaling result. See the CoffeeBeanery README and the performance page.
- Cross-replica result-cache invalidation (C# and Java): `PropagatingResultCache` wraps any `IResultCache` (a cache outage degrades to a miss, never a hit; a failed invalidation marks the cache suspect and self-heals; `ApplyRemote` is idempotent by event id), the provider-independent `IResultCacheInvalidationPublisher` contract, and outbox glue (`OutboxResultCacheInvalidationPublisher`, `ResultCacheInvalidationConsumer`, wire format `foundgine-result-cache-invalidation-v1`). Shared vectors in `src/conformance/result-cache-invalidation.json`; see `docs/RESULT-CACHE.md`.

- Distributed authorized result cache: added Redis/Valkey/Garnet-backed `RedisResultCache` implementations in the C# Redis provider and Java Providers artifact. Both use atomic Lua scripts for generation reads, generation-fenced result writes, handle storage and O(1) global invalidation. Cache records carry a generation fence and expire by TTL; missing generation keys initialize with a fresh random epoch to avoid zero-generation reuse after eviction; invalidation does not use wildcard key deletion. Payload serialization is an explicit host-supplied codec because result rows may contain application/provider-specific object graphs. C# and Java use language-specific default prefixes; cross-language cache sharing is intentionally not claimed because payload, canonical key and handle formats are not yet a shared protocol. Added explicit shared result-cache namespace and HMAC handle-secret configuration to C# and Java `FoundgineOptions`; all replicas must set the same stable namespace and at least 32-byte handle-signing key/key ring from a secret manager. Defaults remain random per engine and therefore intentionally do not share results or handles across replicas. Added KEDA/horizontal-scaling configuration and operational guidance in `docs/RESULT-CACHE.md`. Live multi-process Redis integration tests and full .NET/Maven verification remain required before production validation.
- Java Runtime: opt-in authorized result caching with bounded process-local storage, TTL, row-count limits, opaque HMAC result handles and `IFoundgineResultHandles`. Every handle fetch re-enters the normal authentication, warrant trust/replay/revocation, semantic resolution, authorization and execution-time revalidation pipeline before a cache hit can be returned. Result keys include authority partition, authorization fingerprint, exact plan and canonicalized runtime context; warrant digests are not used as cache identity. Mutations wired through the service registry invalidate cached rows before provider dispatch, including failed or in-doubt dispatches. `ExecuteApprovedAsync` remains uncached. External writes remain visible after TTL expiry; `MemoryResultCache` remains process-local, while the new Redis implementation supports shared storage across replicas. Cache contracts and the in-memory implementation live in Runtime in both C# and Java; Core retains only the immutable `ResultCacheInfo` carried by `ExecutionResult`. Cache lifecycle tests now live with the Runtime implementation, alongside runtime cache/handle parity tests. Mutation invalidation is wired through service registration but still needs a dedicated end-to-end mutation/cache regression test.



## 3.4.3 — November 29, 2026

### Fixed

- WebAssembly: the SSE conformance test looked for the shared vectors in `conformance/` at the repository root instead of `src/conformance/`, so `cargo test` failed and blocked the WebAssembly publish job. Test path only; no library change.
- **CI: security tests that skipped silently now run, and a guard fails the build if any skip.** The .NET PostgreSQL E2E and event-store steps never set `FOUNDGINE_POSTGRES_CONNECTION_STRING`, and the Java PostgreSQL job set no PostgreSQL or Redis variable, so those tests were skipped while the jobs were green. Added `security-full-sweep` (.NET) and extended `java-postgres-e2e` (Java) to start PostgreSQL and Redis and run every test project, added `security-live-mcp-fuzz` and `java-security-live-mcp-fuzz` (live MCP protocol fuzz of the running .NET and Java servers on every build), and added `tools/ci/verify_security_tests.py`, which discovers security tests from source and fails on any skipped or never-executed one. All three jobs feed the penetration gates. Website and docs wording updated to match.
- **Security, C# core:** `SemanticAuthorizer` did not apply read policy to filters or ordering. A caller who could not read a field (for example `Supplier.RiskScore` as a warehouse operator) could filter or order on it and infer its value or rank from the results. Authorization of a `SemanticOperation` (used by the engine and the EF reader) now refuses such queries with `SemanticAuthorizationException`, covering field, AND/OR, relationship and aggregate filters and ordering through relationship paths. The contract-less `Authorize(SemanticOperation)` overload now refuses filters and ordering that cross a relationship. The older `Authorize(SemanticGraph)` overload is unchanged and does not check query options; it is not used by the engine or the EF reader, which authorize the `SemanticOperation`. New `Authorize(SemanticContractSnapshot, SemanticGraph)` overload checks the filter and ordering in `graph.Options` (tests: `SemanticGraphQueryOptionsAuthorizationTests`). Migrate callers to it, then retire the contract-less graph overload.
- **Java core, parity with C#:** `SemanticAuthorizer.authorize(SemanticGraph)` had the same gap (it copied `graph.options()` through unchecked; the engine and JPA provider use the operation overload and were not affected). New `authorize(SemanticContractSnapshot, SemanticGraph)` overload checks the filter and ordering with the same rules as the operation path (test: `GraphQueryOptionsAuthorizationTest`, mirrors the C# `SemanticGraphQueryOptionsAuthorizationTests`). The contract-less graph overload is documented as not checking query options and should be retired once callers migrate. The earlier C# side-channel test used the unsupported `Gt` operator, so it passed without reaching authorization; it now uses `Eq` with a positive control.
- **Behaviour change, Java core:** `JsonReadIntentAdapter` now refuses wrong-typed values instead of coercing or ignoring them (`limit`, `offset`, `order`, `children`, `relationshipPath` and string properties), refuses content after the first JSON document, and no longer returns Jackson error text to the caller.

### Verification

- 29 November 2026, 3.4.3 version bump: TypeScript tests (18 passed), Python tests (84 passed, wheel and sdist build as 3.4.3) and `cargo test` for the WebAssembly crate pass. .NET and Java were not rebuilt after the bump; the runs below predate it.
- The CI changes were validated as YAML and the guard script was exercised against synthetic TRX and JUnit reports (pass, one skipped, one missing).
- 28 November 2026, .NET 10: `dotnet build` and `dotnet test` on `Foundgine.sln` succeed, including the PostgreSQL end-to-end suites run against a PostgreSQL container (zero failures). Java: `mvn -U clean verify` on the Maven reactor passes (13 modules, BUILD SUCCESS, tests passing), including the Starter and Advanced samples (Advanced: 443 tests run, 0 failures, 0 errors, 1 skipped). See `docs/TESTING.md`.

### Added

- Intent-boundary red-team suites (`IntentRedTeamPenetrationTests` / `IntentRedTeamPenetrationTest`). They and the injection corpus suites are now required by the C# and Java penetration gates.

### Fixed (earlier)

- Java core: `SemanticAuthorizer` now applies read policy to fields, relationships and entities referenced by a node's filter and ordering, not only to its selections. Previously a caller who could not read a field (for example `Supplier.RiskScore` for a warehouse operator) could still filter or order on it, and the resulting row count or row order let them recover the value by bisection. Such queries are now refused with `SemanticAuthorizationException` (a 403 at the intent boundary) instead of being run or silently ignored; filters and ordering on readable fields are unchanged. The check covers field, AND/OR, relationship and aggregate filters, ordering through relationship paths, and fails closed on unrecognised expression types. Tests: `QueryOptionsAuthorizationTest` (core) and the existing `IntentInjectionCorpusTest.filteringOnAFieldTheCallerCannotReadDoesNotLeakItsValue` (supply-chain-advanced). The C# `SemanticAuthorizer` had the same gap; see the next entry.

## 3.4.2 — November 26, 2026

### Added

- C# Advanced Supply Chain: wire the typed `place_order` / `cancel_order` mutation dispatcher into the canonical API host. MCP `foundgine_mutation` and GraphQL `foundgineMutation` now share one DI-owned dispatcher and approval lifecycle; both transports enforce the same 64 KiB request ceiling. Mutation JSON rejects duplicate properties and unknown nested order-line properties. Receipts and audit entries retain correlation IDs. Customer ownership validation is consistent between preview and execution, including the tenant-B Charlie fixture. Tests cover approval single-use/context binding, replay, cross-tenant denial, both adapters, correlation IDs, duplicate/nested-property rejection and tenant-B place/cancel lifecycle. The Advanced test project references the API adapter project so those adapter tests compile as part of the suite. The approval and mutation stores remain in-memory sample fixtures, not production durability claims.
- C# Advanced Supply Chain: document the deliberate C#-only scope of the optional agent integration, benchmark projects and database project; No parallel Java demonstration is required for these language-specific examples. Java and C# retrieval capability parity is covered by the existing Advanced retrieval capability tests in both source trees.


- C#: `FoundgineEntityMapBuilder.Convention(...)` maps every unmapped model member to the storage member with the same name and CLR type (value types and `string`; strict, with an ignore list), and `FoundgineIdentityEntityMap<T>` in `Foundgine.Core` is the type-onto-itself shorthand. `IdentityEntityMap<T>` in the EF provider now delegates to it (it also accepts strongly typed id structs, which it previously skipped). Tests: `FluentConventionMapTests`.

- C#: the model compiler applies three defaults. (1) An entity map alone defines an entity: a model with no `FoundgineModelConfiguration` and a storage type with no `FoundginePersistenceConfiguration` take their type names, and `FoundgineModelBuilder.Semantic<T>(...)` / `Persistence<T>(...)` configure either inline. (2) With no `HasKey`, a mapped member named `Id` is the primary key. (3) A relationship with no connection gets its foreign key from member names (`N + "Id"` or `T + "Id"`, pointing at the target's `Id`, same CLR type); explicit connections win, and nothing is inferred for self-relationships or models related more than once. Error text changed: a relationship that cannot be resolved now says "no foreign key found by convention". Tests: `FluentConventionDefaultsTests`.

- Java: durable mutation execution recovery. `IMutationExecutionLedger` (in `com.foundgine.runtime.recovery`) is a write-ahead record per (tenant, subject, idempotency key) with create-if-absent and compare-and-set updates, in three implementations: `InMemoryMutationExecutionLedger`, `FileMutationExecutionLedger` (append-only JSON-lines journal, forced to disk before each call returns, a torn final line is ignored and any other unreadable line fails closed) and any host-provided transactional store. Records move through `STARTED`, `COMMITTED`, `ABORTED` and `IN_DOUBT`. `MutationRecovery` resolves executions the engine could not settle (a crash or lost response past the lease, a provider failure after dispatch, or a commit whose success audit event was never acknowledged), and an operator can resolve an `IN_DOUBT` record by hand. Success audit repair is at-least-once. `FoundgineOptions.mutationLedger(...)` and the dependency-injection wiring pass the ledger to `FoundgineMutationEngine`; without a ledger, idempotency keys are ignored. `MutationInDoubtException` reports an outcome the engine cannot know.
- Java: `IMutationReconciler` is an optional provider capability that decides from the provider's own durable state whether a dispatched mutation committed (typically a marker row written in the same transaction as the mutation). `MutationReconciliationQuery` and `MutationReconciliationVerdict` define the fencing contract. When `FoundgineOptions` sets no reconciler, the mutation provider is used if it implements the interface. The MCP server exposes `foundgine_mutation_reconcile`.
- Java: `PostgresMutationMarkerProvider` (`com.foundgine.providers.storage.sql.mutation.postgres`) is the PostgreSQL reference for `IMutationReconciler`. It owns the transaction, writes a marker row keyed by the engine's execution request id and runs a non-committing `PostgresBatchedMutationExecutionProvider` in the same transaction, so the marker is durable exactly when the mutation is. `reconcile` fences by inserting a `fenced` row under the same primary key: it waits for an open execution up to a configurable lock timeout (then answers unknown), and a late execution that finds the key taken cannot commit. A failure before commit that was rolled back is reported as `MutationNotAppliedException`; a failure at commit, or a rollback that itself fails, is never reported as not applied and is recorded as in doubt. Without a request id no marker is written and the original failure is kept. The marker table name must be a plain identifier. `ensureSchema()` creates the table. Opt-in test: `PostgresMutationMarkerProviderE2ETest` (set `FOUNDGINE_POSTGRES_CONNECTION_STRING`).
- Conformance: `src/conformance/mutation-ledger-journal.jsonl` and `mutation-ledger-scenarios.json` (generated by `tools/generate_mutation_ledger_journal.py`) fix the `foundgine-mutation-ledger-v1` journal form, and Java `MutationLedgerConformanceTest` asserts byte-for-byte record round trips, latest-version-wins reading, the unresolved list, a torn final line being ignored and a corrupt line failing closed. C# `MutationLedgerConformanceTests` (in `Foundgine.Security.Tests`) asserts the same.
- C#: `Foundgine.Runtime.Recovery` ports the mutation execution ledger: `MutationExecutionState`, `MutationExecutionRecord`, `MutationExecutionRecordJson` (the same `foundgine-mutation-ledger-v1` journal form as Java), `IMutationExecutionLedger` (async), `InMemoryMutationExecutionLedger` and `FileMutationExecutionLedger` (append-only journal flushed before each call returns, torn tail ignored, corrupt line fails closed, exclusive-open `.lock` file released by the OS when its holder dies). `MutationRecovery` (async; `ReconcileAsync`, `SweepAsync`, operator `ResolveAsync`) resolves `Started`-past-lease, `InDoubt` and unacknowledged-audit executions through the provider's `IMutationReconciler`, with at-least-once success-audit repair, three compare-and-set attempts, and a `MutationReconciliationReport`; `MutationInDoubtException` and `MutationInProgressException` are ported. `FoundgineMutationEngine` now uses the ledger (see the next entry). `MutationExecutionRecordJson` escapes strings exactly as Java's Jackson does (only `"`, `\` and control characters below U+0020; all other text, including non-BMP characters, U+007F, U+0085, U+00A0 and U+2028/2029, is raw UTF-8), so journals are byte-identical across runtimes. Tests: `MutationLedgerConformanceTests` (including a Jackson escaping check and a non-ASCII file round trip) and `MutationRecoveryTests` (every reconcile path, CAS retry and exhaustion, audit repair, manual resolution) and `FileMutationExecutionLedgerProcessTests`, the C# counterpart of Java's process test: it spawns `Foundgine.Security.Tests.LedgerChild` to run one winner per key under four racing processes, no lost compare-and-set updates, two instances in one process, a live lock holder that is never evicted, and writers killed at arbitrary points leaving a readable ledger.
- C#: `FoundgineMutationEngine` ports the Java ledger flow. New optional constructor parameters `auditLog` (default `InMemoryAuditLog`), `ledger`, `reconciler` (default: the provider when it implements `IMutationReconciler`) and `leaseDuration` (default `DefaultLease`, 5 minutes). With a ledger, an execution carrying `ExecutionContextKeys.IdempotencyKey` is recorded write-ahead before the warrant is consumed and the provider is called; a retry of a committed key returns the original result and receipt without spending the warrant or calling the provider; a key still within its lease throws `MutationInProgressException`; a failure other than `MutationNotAppliedException` throws `MutationInDoubtException` and leaves the key in doubt until `Recovery` reconciles it. `MutationExecutionResult` gains a trailing `Receipt`; `ExecutionContextKeys` gains `CorrelationId`, `IdempotencyKey` and `ExecutionRequestId` (the engine removes a caller-supplied request id and, for ledgered runs, sets its own). New exceptions `MutationCommittedUnrecordedException` and `MutationAuditPersistenceException`. The engine now also writes dry-run, approval, denial, failure and success audit events and builds an `ExecutionReceipt`, as Java does; a success audit event that cannot be persisted throws `MutationAuditPersistenceException` instead of reporting success. `IFoundgineMutations` gains a default member `Recovery` (null without a ledger). Behaviour without a ledger is otherwise unchanged, and authorization, lowering, certification and trust failures are still thrown synchronously. Built and tested on 28 November 2026: the full .NET solution builds and its tests pass (see Verification in `docs/TESTING.md`).
- C#: `PostgresMutationMarkerProvider` (`Foundgine.Providers.Storage.Sql.Mutation.Postgres`) ports the Java PostgreSQL reference for `IMutationReconciler`: marker row and mutation in one provider-owned `READ COMMITTED` transaction, fencing on `ReconcileAsync`, and `MutationNotAppliedException` only after a successful rollback. It differs from Java in four places: it re-reads the marker before commit, so work that swallowed a statement error is not reported as committed; only a unique violation from the marker insert is described as a taken request id; a lock timeout under 1 ms is rejected, because PostgreSQL reads 0 as no timeout; and a failure while disposing after commit does not replace the result.
- C# MCP: `FoundgineMcpMutationTools` gains `foundgine_mutation_reconcile`, with the same status names and JSON fields as Java. It verifies the approval token without consuming it, searches only the caller's tenant/subject scope and never executes the mutation. Unlike Java, which lists the tool only when a ledger is configured, the C# tool is always listed with the class and fails with a "not configured" error without a ledger.
- C# MCP fix: `foundgine_mutation_execute_approved` now passes the approval id to the engine as the idempotency key (`mcp-approval:<id>`, or its SHA-256 when the id is not a safe identifier), as Java does. Without it, MCP mutations were never recorded in the execution ledger and could not be reconciled. Tests: `McpMutationReconcileTests`.
- C# tests: `PostgresMutationMarkerProviderE2ETests` (in `Foundgine.E2E.Tests`, opt-in through `FOUNDGINE_POSTGRES_CONNECTION_STRING`; the table-name and timeout checks always run) covers commit, rollback, fencing, an open execution, a swallowed statement error, a unique violation inside the mutation, and an update through the default delegate. Run against a real PostgreSQL container on 28 November 2026 and passing.
- C#: `FoundgineOptions.MutationLedger`, `MutationReconciler` and `MutationLeaseDuration`, and the dependency-injection registration of `IFoundgineMutations`, pass the ledger, reconciler, lease and the registered `IAuditLog` to `FoundgineMutationEngine`. An `IMutationExecutionLedger` or `IMutationReconciler` registered in the service collection is used when the option is null. Without a ledger, idempotency keys are ignored.
- C# tests: `MutationEngineLedgerTests` (in `Foundgine.Security.Tests`) runs the real `FoundgineMutationEngine` against a fake provider: replay of a committed key without a provider call, same key with a different plan, key ignored without a ledger, malformed key thrown synchronously, abort on `MutationNotAppliedException` and retry, in-doubt refusal, in-progress lease, success-audit failure, unrecorded commit, and dry-run/approval/denial audit with the approval on the receipt.
- C#: `ExecutionReceipt` gains an optional trailing `CorrelationId` parameter (default `null`), matching Java, so ledger records round-trip the receipt's correlation id.
- C#: provider reconciliation contract in `Foundgine.Core.Execution.Mutation`: `IMutationReconciler` (async), `MutationReconciliationQuery`, `MutationReconciliationVerdict` (`Applied` requires an evidence fingerprint; `NotApplied` is binding under the fencing contract) and `MutationNotAppliedException`. `ExecutionReceipt.WithOutcome` copies a receipt with a new status, result fingerprint and completion time. `AuditCategory` gains the read and mutation categories Java already has, and `AuditEvent` gains an optional trailing `CorrelationId` and `CreateCorrelated`.
- C# fix: idempotency keys and operator ids are validated with a full-string match. The previous `$` anchor also accepted a trailing newline (`"k\n"`), which Java rejects.
- Java tests: `FileMutationExecutionLedgerProcessTest` runs the file ledger across real operating-system processes: one winner per key under four racing processes, no lost compare-and-set updates, two ledger instances in one JVM, a live lock holder that is never evicted, and writers killed at arbitrary points leaving a readable ledger. Also `FileMutationExecutionLedgerTest`, `MutationRecoveryEngineTest` and `McpReconcileRoundTripTest`.

### Changed

- C# Supply Chain samples: Advanced drops the `HasKey(x => x.Id)` lines (16 of 17), 8 of its 11 explicit connections (only the Product/ProductComponent ones remain) and 3 model configurations that only set the type name; the starter drops the `HasKey` calls, 8 of its 10 connections (`SalesOrder.Lines` and `CatalogProduct.InventoryPositions` use other key names) and the four empty `Plain<T>` configurations. Table names stay explicit because they are not the type names.
- C# Supply Chain samples: the Advanced sample's 17 hand-written identity entity maps (`SupplyChainEntityMaps.cs`) are replaced by `FoundgineIdentityEntityMap<T>` registrations in `SupplyChainModel` (same fields, same order); the starter sample drops the unreferenced `Domain/Mappings.cs` and `Domain/StorageModels.cs`.

- C#: the open-intent protocol adapters moved out of the Advanced Supply Chain sample into reusable packages. `Foundgine.Runtime` defines `IFoundgineIntentHandler` and `IFoundgineIntentPrincipalProvider`, with results carrying a transport-neutral `FoundgineIntentOutcome`; `Foundgine.Providers` adds `MapFoundgineIntentEndpoints()` and the `foundgine_intent` MCP tool; `Foundgine.Extensions.GraphQL` adds `FoundgineIntentGraphQLResolver`. The sample keeps `SupplyChainIntentService`, `IntentCaller` and `SupplyChainIntentHandler`. All three adapters require an authenticated principal; the sample's `X-Foundgine-*` header bridge runs only in Development.
- CI: the C# penetration jobs moved from `security.yml` into `csharp-build.yml` (which keeps dependency audit, SBOM and ZAP). Both `csharp-build.yml` and `java-build.yml` now use the same layout: semantic, adversarial and authorization penetration jobs, 30-minute timeouts, evidence upload on failure, a guard that fails when no tests executed, and one aggregate gate (`security-penetration-gate` / `java-security-penetration-gate`) that blocks NuGet and Maven Central publication.
- CI: the SupplyChain GraphQL/MCP penetration jobs now set `FOUNDGINE_SUPPLYCHAIN_PENTEST=1`; previously every case was skipped.
- Java: `RedTeamHarnessPenetrationTest` runs the `foundgine-redteam` harness under Maven; the Java penetration job previously never executed it.
- README: added a C# Penetration Tests badge and pointed the Java badge at the aggregate gate.

- Java: `FileMutationExecutionLedger` now takes an operating-system advisory `FileLock` on its `.lock` sidecar file instead of creating and deleting the lock file. The lock is released by the OS when its holder dies, so a crashed process no longer leaves a stale lock, a live holder is never evicted after a timeout (two processes could previously end up holding the same lock after clearing it), and the lock file is never deleted. Two ledger instances in one JVM wait for each other. Lock acquisition still times out after 30 seconds.

### Fixed

- Java: mutation plan fingerprints are now identical in every JVM. The fingerprint document is built with insertion-ordered maps; `Map.of` iterates in a different order in each JVM, which changed fingerprints across restarts and replicas and broke approvals and idempotent retries. Fingerprint values differ from earlier releases, so issue new plan approvals after upgrading.

## 3.4.1 — November 23, 2026

### Added

- Documentation: the top-level `README.md` is now a short overview; the alias-grounding example moved to a full page, `docs/ALIAS-EXAMPLE.md` (added to the MkDocs nav and docs index), and the ambiguity example links to `docs/GROUNDING-DECISIONS.md`.
- `foundgine-extensions` (Java): `GraphQLHttpHandler` (`com.foundgine.extensions.graphql.http`), the Java counterpart of the C# `GraphQLHttpEndpoint`: bearer-authenticated POST on the JDK's built-in HTTP server, parse, host `authorize` hook, fail-closed `queryRootRoles`, optional mutations, and nested result assembly from the flat row/cell result, plus `QueryProjectionTest`. The module now declares `jackson-databind` explicitly.

- `Foundgine.Extensions.GraphQL` now ships the HTTP endpoint (`Http/GraphQLHttpEndpoint.cs`, namespace `Foundgine.Extensions.GraphQL.Http`). `app.MapFoundgineGraphQL(o => ...)` maps a bearer-authenticated `POST` onto the secure query and (optionally) mutation executors, with fail-closed `QueryRootRoles`, an `Authorize` hook for claim-based rules, `AllowMutations` and `Path` options. It replaces the two copies in the Foundgine.Shop sample and the SupplyChain benchmark API, which now keep only their own rules (`ShopGraphQL.cs`, `BenchmarkGraphQL.cs`). The library project gains a `FrameworkReference` to `Microsoft.AspNetCore.App`.
- Documentation: new pages `docs/GRAPHQL-HTTP.md` and `docs/DOMAIN-PERSISTENCE-MAPPING.md` (added to the MkDocs nav), with pointers from the Mapping, AOT, Getting started and Extensions pages.
- `MappingSourceEmitter` (`Foundgine.Core/Mapping`) emits a `MappingModel` as plain C# (no reflection, JSON, `typeof` or lambdas; deterministic output), and the mapping harness gains an `emit` mode plus generated-vs-runtime structural checks and a regenerate-and-diff check (`regen-generated.sh`).

- C# Advanced Supply Chain sample: canonical intent endpoint, matching the Java sample's wire format. `POST /intent`, `POST /intent/explain` and `GET /intent/capabilities` plus the `foundgine_intent` MCP tool run a provider-neutral `ReadIntent` through a real `IFoundgine` engine per (tenant, role), with the caller taken from `X-Foundgine-Tenant` / `X-Foundgine-Role` and never from the body. New: `Semantic/Intent/*` (`SupplyChainIntentService`, `IntentCaller`, `SupplyChainRows`, `EvidencingProvider`), `Semantic/Api/Mcp/IntentEndpoint.cs`, `Semantic/Tests/CanonicalIntentEndpointTests.cs`.

- Java comparison sample (`src/java/samples/foundgine-comparison`): a baseline `spring-shop` (Spring Boot, JPA, Spring for GraphQL, Spring Security JWT) and a `foundgine-shop` (`ShopModel`, `ShopPolicy` row-level predicate, `ShopAuth` JWT and claims-to-warrant bridge, `ShopGraphQL`, `Main`, four JPA entities) over the same legacy schema, rules and parity queries as the C# comparison. `run.sh` starts both apps (:5001 Foundgine, :5002 Spring baseline) and runs the two-app `tools/parity.py` diff; `./run.sh foundgine` checks Foundgine alone. The README reports measured line counts (Foundgine 460 vs baseline 367, excluding the reusable 330-line `GraphQLHttpHandler`) and says where Foundgine costs more.

### Changed

- Enforced delegation-chain trust and revocation checks in `FoundgineMutationEngine`, matching the read execution boundary.
- Wired mutation-engine revocation and delegation-trust dependencies from `FoundgineOptions` and dependency injection.
- Revalidated warrant trust/revocation immediately before mutation dispatch and checked the revocation sequence after provider completion.
- The SupplyChain benchmark API no longer runs the temporary Development-only second mutation execution that printed exceptions (it was marked for removal and does not belong in a library endpoint). `app.MapFoundgineGraphQL()` without configuration no longer exists; callers must list their query roots.

### Fixed

- `Foundgine.Shop/Auth.cs`: `.Select(...)` was called on a collection expression (CS9176); it now uses `new[] { ... }`.

### Repository

- Removed internal working notes and assistant-tooling files, and reworded status notes in READMEs and docs so they describe the project rather than the environment it was authored in. `AGENTS.md` is now `CONTRIBUTING.md`.

### Release metadata

- Version: `3.4.1` across `Directory.Build.props`, `src/java/pom.xml` (`<revision>`), the TypeScript, Python and Rust/WebAssembly SDK packages, the MCP manifests (`mcp.json`, `.well-known/mcp.json`), the documentation and the website.

## 3.4.0 — November 18, 2026

### Added

- Added bounded FIFO provider-plan cache admission with single-flight compilation, race-safe replacement/eviction, and permanent per-engine namespace invalidation. `FoundgineEngine.InvalidateProviderPlanCache()` is a lifecycle operation: hosts must stop routing and drain in-flight requests first. Cache retirement does not touch warrant replay, revocation, or signing-key state.
- Connected the existing warrant delegation trust and revocation guards to the read execution pipeline. Delegated warrants now require an explicit root issuer, a complete root-to-leaf chain, and a configured delegation trust resolver. Warrant-backed discovery and execution fail closed when no revocation store is configured; the revocation sequence is checked again after provider execution to detect concurrent state changes.
- Java parity for batched warrant revocation lookup: `IBatchedSecurityWarrantRevocationStore` / `SecurityWarrantRevocationLookup` in core, a single-round-trip Lua `lookup` in `RedisSecurityWarrantRevocationStore`, an anchored `lookup` in `AnchoredSecurityWarrantRevocationStore` (one anchor read, no write in steady state), `SecurityWarrantRevocationGuard` using the batched snapshot when available, and `SecurityWarrantRevocationSnapshot.assertUnchanged(snapshot)`. The supply-chain benchmark filter uses the batched lookup.
- Added provider-plan cache namespace-retirement tests, including an in-flight compilation racing namespace invalidation.

### Changed

- Preserved the conservative per-warrant provider-plan cache partition. An authority-equivalence cache-key optimization was not adopted because it needs additional proof that compiled plans contain no subject-specific or request-specific values.
- `HighAssurance` supplies an in-memory revocation store only as a local-development default. Production hosts must configure a durable, shared revocation store and a delegation trust resolver when delegation is enabled.

- Redis revocation stores (C# and Java) no longer fail closed on out-of-order completion of concurrent calls: a reply is compared with the highest sequence observed *before the request was sent*, so genuine rollbacks are still detected while reordered concurrent replies are not mistaken for one.

### Changed

- Updated the wiki overview and MkDocs navigation to make the new **Why Foundgine?** page a prominent starting point for evaluators.
- Updated the website homepage with an enterprise-value section explaining the problem Foundgine solves and highlighting less duplication, more control and lower complexity. Added links to the detailed wiki and commercial strategy.
- Kept commercial claims evidence-led: the documentation describes potential benefits and recommends measuring them in a representative pilot rather than asserting unverified savings percentages or guaranteed risk reductions.
- Warrant replay stores are now bounded. `ISecurityWarrantReplayStore` gains `TryConsume(warrantId, nonce, expiresAt)` / `tryConsume(warrantId, nonce, expiresAt)` as a default interface method (existing custom stores keep working), and `SecurityWarrantReplayGuard` passes the warrant's expiry. `MemorySecurityWarrantReplayStore` previously grew forever and now evicts entries after expiry plus a one-minute skew grace. `FileSecurityWarrantReplayStore` previously re-read an ever-growing file on every consume and now compacts expired lines (new lines are `HEX<TAB>retainUntilMillis`; legacy bare-hash lines are still read and kept). The Java file store now fsyncs appends like the C# one. Shared stores (Redis, SQL) should override the new overload to set a TTL.

### Removed

- Stale nested copies of `Foundgine.Providers.Orm`, `Foundgine.Providers.Orm.Generator` and `Foundgine.Providers.EntityFrameworkCore` under `src/csharp/Foundgine.Providers/` (they were excluded from the build and had diverged from the top-level projects), five `*.migration-backup` test files, one `*.java.bak`, and a stray `src/python/.pytest_cache`. Added `src/csharp/ci/verify-no-stale-nested-projects.sh` and ignore rules for `*.migration-backup`, `*.bak`, `*.orig`, `*.rej`.

### Known limits

- The concurrent revocation sequence check detects a change during provider execution but cannot roll back side effects a provider has already committed; strict atomic revocation-versus-side-effect guarantees require provider transaction/authorization coordination.
- The revocation-store interface has no freshness/health contract, so distributed-store staleness must be handled by the concrete store implementation before production use.

### Performance evidence

- Recorded a preliminary C# SupplyChain closed-loop run in `docs/performance/SUPPLYCHAIN-CSHARP-PRELIMINARY-RESULTS.md`. On the `sc-cs-orders-customer` read scenario, the plain Hot Chocolate + EF Core baseline had about 2.3x to 3.1x the throughput and lower p99 than the Foundgine arm at concurrency 1, 8 and 16 (the cells where both were valid); both arms were invalid from concurrency 64. This is preliminary and not claim-grade: one scenario, no recorded equivalence gate or resource telemetry, no Java results. The page lists likely causes as hypotheses with checks. The website performance page links to it.

- Added `tools/foundgine-perf/java/` (generate-baseline, generate-foundgine and verify-migration-provenance scripts), mirroring `tools/foundgine-perf/csharp/`, with `tests/test_java_migration_scripts.py`.

### Fixed

- Java SupplyChain benchmark arms did not start under Spring Boot 4: both applications now depend on `spring-boot-starter-flyway` (Flyway auto-configuration is no longer part of `flyway-core`, so no migration ran and Hibernate validation reported a missing table), and the Foundgine arm marks the anchored revocation store `@Primary` so the readiness controller and filter no longer see two `ISecurityWarrantRevocationStore` beans. Also: both Java arms override `graphql-java` to 25.0 (the parent pins 22.3, which breaks Spring GraphQL 2.0 with `NoClassDefFoundError: org.dataloader.DataLoaderOptions$Builder`); the Foundgine arm creates the revocation anchor table only after its Flyway migration (`@DependsOn`), and the compose profile sets `SUPPLYCHAIN_SEED_DEMO=false` so the harness alone seeds both arms. Both Java arms also compile with `-parameters` (the parent is not `spring-boot-starter-parent`, so Spring GraphQL `@Argument` names were missing), and the Foundgine arm now includes `spring-boot-starter-web` (without it the application was not a web app and Spring Security had no `HttpSecurity`). Not yet rebuilt or run; verify with `docker compose ... up -d --build` and the schemaparity/armauthz gates.

- Split the SupplyChain benchmark Postgres init script into `tools/foundgine-perf/compose/csharp/supplychain-init.sql` and `compose/java/supplychain-init.sql` (each creates only its runtime's databases); `compose/supplychain.yml` mounts both. This only changes first-time database creation: on an existing Postgres volume the init scripts do not re-run.

- Fixed the `Publish NuGet packages` step in `.github/workflows/csharp-build.yml`: it still required exactly four packages after the package restructuring, so publishing failed with "Expected exactly four packages to publish" even though validation accepted the ten expected packages. It now requires ten, consistent with the validation steps.

- **Four NuGet packages, aligned with the four Maven artifacts.** .NET now publishes exactly `Foundgine.Core`, `Foundgine.Runtime`, `Foundgine.Providers` and `Foundgine.Extensions` (Java: `foundgine-core`, `-runtime`, `-providers`, `-extensions`). `Foundgine.Providers` bundles the ORM, EF Core, Redis, Microsoft Agent Framework, pgvector and Elasticsearch assemblies plus both generators; `Foundgine.Extensions` bundles the GraphQL, Temporal and Keycloak assemblies and depends on `Foundgine.Providers`. They are produced by two packaging-only projects (`Foundgine.Providers.Package`, `Foundgine.Extensions.Package`) because the integration projects reference `Foundgine.Providers` and cannot be compiled into it; the integration projects are now `IsPackable=false`. C# source layout, namespaces and project references are unchanged; install snippets for the former separate packages now point to `Foundgine.Providers` or `Foundgine.Extensions`. Updated the `csharp-build.yml` package validation and publish steps (four packages, new content checks) and `ci/pack-providers.sh` / `ci/verify-providers-package.sh`. Run `ci/pack-providers.sh 3.4.0` and the CI validation before tagging.

### Release metadata

- Updated the .NET (`Directory.Build.props`) and Java (`src/java/pom.xml` `<revision>`, generated flattened POMs) canonical versions, the TypeScript, Python and Rust/WebAssembly SDK package metadata and lockfiles, client user-agent/`clientInfo` versions, MCP manifests (`mcp.json`, `.well-known/mcp.json`), README release notes and install snippets, module READMEs, the packages page, website metadata and footers, `llms*.txt` and the documentation coverage pages to `3.4.0`.
- The Microsoft Agent Framework adapter, Java PostgreSQL migrations and Redis/shared-state work previously listed after the `v3.3.5` tag are now part of the `3.4.0` source. Because this is a minor release, note the package restructuring under **Changed**: optional adapters and extensions are separate NuGet packages.

## 3.3.5 — November 15, 2026

### Added

- Added the Python SDK as a source-layout package with a Python 3.11–3.14 test matrix, lint/type-check jobs, package build checks and a PyPI trusted-publishing workflow.
- Added dedicated TypeScript and Rust/WebAssembly SDK workflows for tests, package creation and release publishing. The TypeScript workflow tests Node.js 20 and 22; the WASM workflow runs Rust, wasm-bindgen and JavaScript checks.
- Added shared conformance-vector checks to the SDK CI workflows.

### Changed

- Moved the Python, TypeScript and Rust/WebAssembly SDK package contents to the top level of their respective SDK directories and updated package metadata, lockfiles, build paths and install documentation.
- Updated the .NET and Java canonical versions and SDK package metadata to `3.3.5`.
- Replaced the previous combined CI workflow with dedicated C#, Java, Python, TypeScript and WebAssembly workflows, and updated the npm publishing workflow.
- Updated MCP manifests, README installation instructions, package pages and generated documentation-site metadata for the `3.3.5` release.

### Fixed

- Hardened Java MCP approval-token verification against RSA signature tampering and updated the interoperability test.

## 3.3.4 — November 14, 2026

### Fixed

- Corrected Python SDK Ruff diagnostics: `TokenProvider` union ordering, module/class spacing, and constructor formatting.
- Corrected the C# CI test-report assertion to aggregate executed tests across all TRX reports rather than searching for absent test class names.
- Corrected the Java CI assertion to inspect the actual `FoundgineTemporalWorkflowTest` Surefire report and require a non-zero test count.

### Changed

- Aligned TypeScript, Python, Rust/WASM and their package metadata/client user-agent versions with the Foundgine `3.3.4` release line.
- Added Rust/WASM `listCapabilities()` and `execute()` aliases and top-level notification support while preserving the existing `listTools()` and `callTool()` methods.
- Aligned TypeScript and Rust/WASM URL joining and RFC 3986 path-segment encoding; added Rust/WASM notification replay and reconnect options.
- Added `SDK-PARITY.md` to define platform-runtime versus transport-client contracts and record remaining parity gaps without overstating support.
- Updated current documentation, MCP manifests, package examples and generated Maven flattened POM metadata to `3.3.4`.
- Re-enabled the Java Maven Central publish job for `v*` release tags, gated on the Java build, security penetration and PostgreSQL E2E jobs.
- Made npm and PyPI publication depend on the Rust/WASM SDK test job as well as the applicable SDK and server test jobs.

## 3.3.3 — November 12, 2026

### Fixed

- Corrected the `Foundgine.Providers` NuGet package composition: the package now includes the Foundgine-owned ORM and EF Core provider assemblies, plus the AOT and ORM generators as analyzers.
- Declared EF Core 10.0.0, EF Core Relational 10.0.0 and Microsoft.Extensions.DependencyInjection.Abstractions 10.0.0 as package dependencies instead of bundling third-party DLLs.
- Added CI package checks for required Foundgine assemblies and analyzers, NuGet dependency declarations, and exclusion of third-party EF Core / DI DLLs.

### Changed

- Aligned canonical .NET and Java versions, MCP manifests, install snippets, website metadata and AI reference files on `3.3.3`.
- Updated current package descriptions and READMEs to describe Foundgine 3.x rather than the obsolete product-level “Foundgine v2” label. Historical protocol/schema version identifiers and benchmark evidence labels remain unchanged.
- Preserved the internal ORM, EF Core and generator project boundaries while packaging their Foundgine-owned outputs through `Foundgine.Providers`.

## 3.3.2 — November 12, 2026

### Added

- Added the Java JPA persistence path: an ORM-neutral execution layer, JPA reader and repository APIs, entity-model registration, and Spring Boot JPA auto-configuration.
- Added Java AOT/JPA metadata support, including generated direct-access entity models and a native-image JPA sample with reachability metadata.
- Expanded the Java starter and Advanced Supply Chain samples with JPA-backed persistence examples and integration tests.
- Added the Java ORM/JPA parity plan and package-content checks for the published provider artifacts.

## 3.3.1 — November 11, 2026

### Changed

- Aligned the canonical Foundgine .NET and Java release versions on `3.3.1`
  (`VersionPrefix` in `Directory.Build.props` and `<revision>` in
  `src/java/pom.xml`).

### CI

- `build.yml` and `java-build.yml` no longer hardcode the canonical version.
  `build.yml` reads `VersionPrefix` from `Directory.Build.props` and
  `java-build.yml` reads `<revision>` from `src/java/pom.xml`. A release tag
  must equal that value, and non-tag builds are versioned
  `<canonical>-ci.<run-number>`. This fixes release tags such as `v3.3.1`
  failing with `Release tag … does not match canonical version 3.3.0`, and
  means the next release only needs the two version files bumped.

### Java build

- The root `pom.xml` now activates `maven-source-plugin` and
  `maven-javadoc-plugin` (with `doclint` disabled), so every published module
  produces the `-sources` and `-javadoc` jars Maven Central requires. They were
  previously declared in `pluginManagement` only and never executed.
- `foundgine-aot-generator` is excluded from the Central Portal deployment,
  matching its documented role as a reactor-only annotation processor.

### Providers

- **Java JPA provider (`storage.orm.jpa`).** Hibernate ORM 7.4.15.Final with H2
  2.5.252 and a PostgreSQL persistence unit are now test-scoped dependencies,
  with SQL statement capture, Criteria tuple-query integration tests,
  `EntityManager` ownership checks and owned/caller-owned transaction coverage.
  The provider implementation includes:
  - Scalar translation: typed, per-execution named `ParameterExpression`
    binding for comparisons and every `IN` member; explicit empty and NULL-only
    `IN` handling; mapped-type checks; an ordering allowlist (boxed numerics,
    `BigDecimal`/`BigInteger`, `String`, supported `java.time` types) that
    rejects enum and UUID ordering.
  - Relationship predicates: correlated `EXISTS` and `SOME`/`NONE`/`ALL`
    quantifiers over the authorization-visible child set (ALL is vacuously true
    when no authorized child exists), bounded by `OrmPredicateValidator`
    (256 nodes, nesting depth 8, cycle detection).
  - Authorized relationship aggregates (`COUNT`, `MIN`, `MAX`) as filters, and
    non-paged one-hop aggregate ordering.
  - Aggregate cursor groundwork and execution integration: canonical typed
    cursor values, plan-bound cursor envelope with a SHA-256 fingerprint,
    private aggregate tuple transport, and `JpaAggregateContinuation`
    lexicographic continuation predicates.
  - Opt-in `JpaOrmSnapshotPageSession`: one `EntityManager` and transaction for
    a whole multi-page read. The caller must acknowledge
    `REPEATABLE_READ_OR_STRONGER`, because JPA cannot set or inspect
    isolation portably. H2 and PostgreSQL concurrency tests are defined.
- **.NET EF Core provider.** `Foundgine.Providers.Orm` and
  `Foundgine.Providers.EntityFrameworkCore` carry the explicit, versioned
  `OrmProviderCapabilities` declaration (relationship filters, aggregate
  filters, aggregate ordering, per-parent pagination as separate features), and
  `FluentEfModel.Apply` maps fluent Foundgine metadata onto an EF Core model
  (table, key and column names from the metadata; navigation members ignored).
  Aggregate cursor pagination stays disabled until translation and runtime
  tests pass.
- **Conformance evidence.** The .NET matrix
  (`src/csharp/conformance/orm/provider-conformance-matrix.json`) and the Java
  plan (`src/java/conformance/orm-jpa-parity-plan.json`) record translation, runtime and
  Native AOT status per capability. Source presence or a configured CI job is
  not counted as passing evidence.

### Samples

- **.NET Supply Chain starter** (`src/csharp/samples/Foundgine.SupplyChain`)
  runs on EF Core with `Npgsql.EntityFrameworkCore.PostgreSQL`, referencing
  `Foundgine.Providers.Orm` and `Foundgine.Providers.EntityFrameworkCore`.
- **Java Supply Chain starter**
  (`src/java/samples/foundgine-supply-chain`) now has a JPA + PostgreSQL read
  path (`SupplyChainJpa`, `SupplyChainSemantics`, `SupplyChainPolicy`) mapping
  `Supplier`, `Warehouse` and `Product`; `SupplyChainSemanticsTest` exercises
  the semantic, authorization and planning half against the in-memory ORM
  source. The MCP transport and mutation path are not wired in this starter.
- Java advanced sample gains `AdvancedJpaSemanticsTest`.
- Starter tutorials and README files updated for the new provider wiring and
  version.
  
### Documentation

- Corrected the ORM provider status table in `docs/wiki/orm-providers.md`:
  Java relationship filters (`SOME`/`NONE`/`ALL`) and aggregate filters were
  listed as unsupported or unqualified, but the JPA predicate translation
  exists. Semantic filter lowering to those
  predicates is not wired, so the shapes still fail closed end to end. The
  .NET cells now state that translation and runtime evidence is
  test-defined, and Java aggregate ordering now lists count, min and
  max.
- Fixed a stale bullet in the Java ORM README
  (`storage/orm/README.md`) that listed relationship quantifiers, aggregate
  filters and aggregate ordering as not implemented, contradicting its own
  step sections.

### Release

- Version: `3.3.1`
- Target framework: `.NET 10` / Java 27
- License: Apache License, Version 2.0

## 3.3.0 — November 11, 2026

### Changed

- Aligned the canonical Foundgine .NET and Java release versions on `3.3.0`.
- Updated NuGet package metadata, Maven reactor and flattened consumer POMs,
  CI package versioning, MCP manifests, installation examples, public
  documentation, website metadata and AI reference files to `3.3.0`.
- Preserved third-party dependency versions; Foundgine release numbering is
  independent of the versions of .NET, Java, xUnit, Model Context Protocol,
  Maven plugins and other external dependencies.
- Fixed Docker metrics summarization under PowerShell strict mode by
  normalizing collector errors to an array and restoring the zero-sample
  error-handling branch.

### Release

- Version: `3.3.0`
- Target framework: `.NET 10` / Java 27
- License: Apache License, Version 2.0

## 2.3.1 — November 9, 2026

### Changed

- Aligned the canonical .NET and Java release versions on `2.3.1`.
- Updated the checked-in Maven consumer POMs, MCP discovery manifests, package
  installation examples, public documentation, website metadata and AI
  reference files to identify `2.3.1` as the current release.
- Aligned the .NET CI build's non-tag package version with the `2.3.1` release
  line (`2.3.1-ci.<run-number>`).
- Removed stale per-package `2.0.0` release-note overrides so all NuGet
  packages inherit the shared changelog metadata.
- Corrected three broken project-reference paths in the Run1 benchmark project.
- Removed a tracked, machine-generated TRX test report that contained stale local
  .NET 9 build paths; retained the human-readable and JSON benchmark reports.

### Release

- Version: `2.3.1`
- Target framework: `.NET 10` / Java 21
- License: Apache License, Version 2.0

### Git tag follow-up — `v3.2.2` (November 10, 2026)

The `v3.2.2` Git tag points to source whose .NET and Maven package versions are still `2.3.1`; it is not a separate `3.2.2` package release. That tagged source moved the Java build to Java 27 and added:

- the Java AOT annotation processor in `foundgine-providers`, its service registration and a processor parity test;
- the Java build guide and Java 27 CI toolchain updates;
- the corresponding Supply Chain sample and annotation-processor wiring updates.

The package version remained `2.3.1`, so these changes are recorded here as a tag follow-up rather than an invented `3.2.2` release section.

## 2.3.0 — November 8, 2026

### Added

- **Fluent configuration API for .NET and Java.** A second, code-first way to
  produce the same `MetadataRegistry` that the `[Foundgine*]` attributes /
  annotations and the AOT generator produce. Each configuration class owns one
  concern — semantic entity and relationships, persistence (table, key, columns,
  indexes), model-member-to-storage-member maps, relationship-to-foreign-key
  connections, and model-to-entity connections — and a single `FoundgineModel`
  subclass registers them. `Build()` validates the whole set and reports every
  problem in one exception; `BuildInto(registry)` adds the result to an existing
  registry and refuses to overwrite ids that are already registered.
  - .NET: `Foundgine.Core.Semantic.Configuration` (`FoundgineModel`,
    `FoundgineModelConfiguration<T>`, `FoundginePersistenceConfiguration<T>`,
    `FoundgineEntityMap<TModel, TEntity>`, `FoundgineConnectionConfiguration`,
    `FoundgineModelConnectionConfiguration<T>`).
  - Java: `com.foundgine.core.semantic.configuration` with the same shape
    (`FoundgineModel.build()` / `buildInto(...)`).
- **Model connections with conversions and authorization.** `HasConnection` /
  `hasConnection` maps a model member to a storage entity; `Maps(source, target,
  convert)` records a `ConversionMetadata` for the type pair, and `Authorize` /
  `authorize` reads the predicate as an expression (never executed at run
  time) into an `AuthorizationPredicate`.
- `ColumnMetadata.MaxLength` and `ColumnMetadata.IsRequired` (.NET), populated by
  `HasMaxLength` / `IsRequired`.
- Samples now configured fluently: the .NET Supply Chain starter
  (`src/csharp/samples/Foundgine.SupplyChain`, `Domain/SupplyChainModel.cs`) and
  the .NET and Java Supply Chain advanced samples. Application code uses the
  `SupplyChainSemantics` handles, which are checked against the compiled registry
  at first use.

### Changed

- **Target framework is now .NET 10.** Every C# project under `src/csharp`
  already built for `net10.0`, while the repo defaults, CI and docs still said
  .NET 9. `Directory.Build.props` now defaults to `net10.0`, the `build.yml` and
  `security.yml` workflows install the `10.0.x` SDK, and every doc, website page,
  `llms*` file and `mcp.json` reads ".NET 10". Java stays on 21.

### Documentation

- Aligned the whole repository and website on `2.3.0`: `Directory.Build.props`,
  `README.md`, `llms.txt`, `llms-full.md`, `docs/`, `docs-site/`
  (install snippets, hero badge and every page footer) and the Java reactor
  (`<revision>` and the flattened POMs).
- `mcp.json` and `.well-known/mcp.json` had drifted to `2.0.3` and now read
  `2.3.0`; `.well-known/mcp.json` also pointed `mcpProject` at a path that does
  not exist (`src/Foundgine.Providers/...`) and now matches `mcp.json`.
- Documented the fluent API in `docs/MAPPING.md`, `docs/PUBLIC-API.md`,
  `docs/ARCHITECTURE.md`, `docs/GETTING-STARTED.md`, `docs/CURRENT-STATUS.md`
  and the website's Get started page.
- Rewrote the sample tutorials for the fluent API: the .NET starter
  tutorial and "explained" guide, and the Java starter tutorial, advanced
  tutorial and "explained" guide. They previously walked through attribute
  declarations and generated `GeneratedSemanticModel` / `GeneratedMetadata`
  types that the samples no longer use.

### Known limits

- Composite primary keys and composite foreign keys are not supported by the
  fluent API (or by Foundgine metadata); `Build()` reports them.
- Type conversions are available on model connections only; entity maps still
  require identical CLR/Java types.
- Convention-based connection fields are not inferred; list each `Maps(...)`.
- Discovery of `FoundgineModel` subclasses by the source generator is not
  implemented; `Build()` runs at startup.

### Release

- Version: `2.3.0`
- Target framework: `.NET 10` / Java 21
- License: Apache License, Version 2.0

## 2.2.1 — September 14, 2026

### Documentation

- Fixed version drift across public docs and the website: several pages
  (`docs/CURRENT-STATUS.md`, `docs/README.md`, `docs/PUBLIC-API.md`,
  `llms.txt`, `llms-full.md`, `docs-site/llms.txt`, `docs-site/llms-full.md`,
  and 21 `docs-site/**/index.html` page footers) still described the .NET line
  as `2.0.1` and/or the Java line as `2.2.0`, even though 2.2.0 already
  aligned the two ecosystems onto a single shared version number. The
  `docs-site` install snippet (`dotnet add package Foundgine.Runtime/Providers
--version 2.0.1`) and the homepage hero badge (`v2.0.1`) had the same
  problem. All now read `2.2.1` consistently.

### CI

- Fixed `.github/workflows/java-build.yml`'s `java-security-penetration` job,
  which called `mvn -pl security/pentest -am verify` — `security/pentest`
  has never been a Maven module (it's the live-scanner script directory, no
  `pom.xml`), so the job failed outright. It now runs
  `security/pentest/run-all.sh` with `SKIP_LIVE=true`.
- Fixed the same underlying bug inside `run-all.sh` itself, plus a second,
  previously-latent one: `ROOT` only climbed one directory from
  `security/pentest`, landing in `security/` (no `pom.xml`) instead of
  `src/java`, which also broke the script's live-check paths
  (`run-nmap.sh`/`run-zap.sh`) whenever `SKIP_LIVE` was unset.
- `publish-nuget` (`build.yml`) previously did not wait on
  `supplychain-sample-tests`, `supplychain-semantic-sample-tests`, or any
  `security.yml` job before publishing to NuGet — the latter was structurally
  impossible, since `needs:` cannot reference a job in a different top-level
  workflow. `security.yml` now also triggers via `workflow_call` (its
  `schedule`/`workflow_dispatch` triggers are unchanged), `build.yml` calls it
  through a new `security-gate` job, and `publish-nuget` now depends on all of
  the above plus `security-gate`.
- `publish-maven` (`java-build.yml`) previously did not wait on
  `java-security-penetration` before publishing to Maven Central. It now does.

### Release

- Version: `2.2.1`
- Target framework: `.NET 9` / Java 21
- License: Apache License, Version 2.0

## 2.2.0 — September 14, 2026

### Security

- Resolved the open question in `docs/SECURITY.md` ("the semantic API's
  response verbosity"): `SupplyChainMcpTools.PolicyProbe` (the sample
  `policy_probe` MCP tool under `src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Api/Mcp`)
  now only returns its full `kind`/predicate/named-claim decision detail
  when the host is running in a development environment
  (`IHostEnvironment.IsDevelopment()`). In every other environment it logs
  the full decision server-side via `ILogger`, keyed by a short opaque
  correlation id, and returns only `{ allowed: false, reference: <id> }` —
  matching the correlation-id pattern `Semantic/Api/Mcp/BenchmarkHost/Program.cs`'s `Execute`
  helper already used for the execution API, so a caller probing many
  `attack` variants can no longer use the response shape to map policy
  boundaries.

### Release

- The C# NuGet packages and Java Maven artifacts now ship as aligned,
  same-numbered releases: `Foundgine.Core`/`foundgine-core`,
  `Foundgine.Runtime`/`foundgine-runtime`,
  `Foundgine.Providers`/`foundgine-providers`, and
  `Foundgine.Extensions`/`foundgine-extensions`.
- Corrected the NuGet package metadata's license expression from `MIT` to
  `Apache-2.0`. The packaged `LICENSE` file was always the Apache License,
  2.0 text; only the `PackageLicenseExpression` in `Directory.Build.props`
  disagreed with it. Added an equivalent `<licenses>` declaration to the
  Java `src/java/pom.xml` parent so both ecosystems advertise the same
  license.
- The Java build previously hardcoded `2.0.0-SNAPSHOT` as a literal string
  in ten separate `pom.xml` files (the parent's own `<version>`, every
  module's `<parent>` reference, and most intra-repo `<dependency>`
  versions), even though a `<revision>` property already existed and was
  already used correctly in a few places (e.g. the sample projects'
  annotation-processor path). That property was otherwise dead — nothing
  read it. `src/java/pom.xml` now sets `<version>${revision}</version>` on
  the parent itself, every module and intra-repo dependency below it
  references `${revision}`, and `flatten-maven-plugin` resolves that
  property into a concrete version in any installed/deployed POM. This
  makes `revision` the single source of truth for the Java release version,
  the equivalent of `VersionPrefix` in `../../Directory.Build.props` for
  the C# tree.
- Added missing `<description>` elements to the `foundgine-runtime` and
  `foundgine-providers` POMs (mirroring `Foundgine.Runtime` and
  `Foundgine.Providers` on the C# side); `foundgine-core` and
  `foundgine-extensions` already had one.
- Version: `2.2.0`
- Target framework: `.NET 9` / Java 21
- License: Apache License, Version 2.0

## 2.1.0 — September 8, 2026

### Samples

- Added a generic, authorization-focused MCP server (`Foundgine.SupplyChain.Advanced.Mcp.Api` under `src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Api/Mcp`) exposing `describe_capabilities`, `read_entity`, `read_relationship`, `write_entity`, and `policy_probe` tools directly against the sample's composed semantic model. This is additive: it runs standalone and is not wired into the Supply Chain E2E harness.

### Fixed

- The commit that added the generic MCP server also deleted `src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Api/Mcp/BenchmarkHost` (the Postgres-backed MCP server the Supply Chain E2E `Agent` and `run-supply-chain.ps1` actually depend on — `get_order`, `get_inventory`, `list_suppliers`, and the rest of the Agent's tool contract) along with its `docker-compose.yml` service and solution entries, without updating the harness. This broke `run-supply-chain.ps1` at step 3/8 with `no such service: mcp-foundgine`. Restored the `MCP.Foundgine` project, its `docker-compose.yml` service, and its `Foundgine.sln` entries so the Supply Chain E2E + PenTest harness runs again.
- Reverted an unrelated, uncommitted in-progress edit to `src/csharp/benchmarks/AgentEndToEnd/Run5/docker-compose.yml` that had stripped its `mcp-foundgine` service block while the project files were left in place, which would have broken Run5 the same way.

### Release

- Version: `2.1.0`
- Target framework: `.NET 9`
- License: MIT

## 2.0.3 — September 7, 2026

### Semantic grounding

- Added `CandidateTruncation` diagnostics to `SemanticLexicalResolver`: when a token's retrieved candidate set exceeds `candidateLimit`, the resolver now records how many candidates were kept vs. discarded, the retrieval score at each side of the cut, and the resulting `MarginGap`. Candidates cut at retrieval time never reach graph search, so previously they were simply gone with no record of whether one might have represented a distinct, legal meaning.
- `GroundingDecision` gains `TruncationRisks` (empty, never null, via `EffectiveTruncationRisks`). When the leading interpretation depends on a token whose highest-scoring truncated candidate falls within the resolver's ambiguity margin of the lowest candidate it kept, the outcome is now `RequiresClarification` instead of `Committed` — the same "don't silently pick a winner inside the margin" policy that already governs surviving interpretations, applied one stage earlier to a candidate that never got the chance to survive or fail on its merits.
- This is diagnostic and fail-closed only: it can turn a `Committed` outcome into `RequiresClarification`, but never the reverse, and it does not change grounding for expressions with no truncation.

### Tests

- Added `SemanticLexicalResolverTests` coverage for the new truncation-risk path: within-margin truncation forcing clarification, clear-margin truncation still committing, and the diagnostic being empty when no truncation occurs.

### Release

- Version: `2.0.3`
- Target framework: `.NET 9`
- License: MIT

## 2.0.2 — September 6, 2026

### Semantic grounding

- Fixed `SemanticLexicalResolver.Ground` so the compact-name fallback (e.g. `customer profile` → `customerprofile`, `purchase order` → `purchaseorder`) is actually reached: the initial per-token retrieval pass now stops as soon as any single token comes back with no candidates, instead of continuing to query the remaining tokens first. Continuing to query every token before falling back was spending the shared retrieval-timeout budget on results that were about to be discarded anyway, which could starve the compact-fallback lookup of the time it needed and made it appear as though the fallback simply hadn't run.
- Fixed a latent `KeyNotFoundException` in the "no lexical candidate" diagnostic: if the compact-name fallback itself also returned no candidates, the resolver could try to look up a token that had never been queried (because retrieval stopped early per the fix above) and crash instead of reporting `GroundingOutcome.Unresolved` cleanly.

### Tests

- Widened the timing margins in `Ground_uses_one_retrieval_deadline_across_compact_token_fallback` (both `Foundgine.Semantics.Tests` and the `Foundgine.SupplyChain.Advanced` sample) so the assertions no longer depend on sub-15ms real-time scheduling precision. Windows' default thread-timer resolution can silently round a `Thread.Sleep(1)` up to ~15ms, which was enough on its own to exhaust the previous 10ms retrieval budget before the compact-token lookup even started. The test now uses a `TimeSpan.Zero` sleep for the always-fast lookup and a 200ms budget with a 500ms fallback delay, comfortably clear of any plausible scheduler jitter, while asserting exactly the same behavior.

### Release

- Version: `2.0.2`
- Target framework: `.NET 9`
- License: MIT

## 2.0.1 — September 5, 2026

### Semantic grounding

- Fixed retrieval timeout accounting so one retrieval deadline is shared across all tokens and the compact-name fallback; provider overruns are detected after synchronous retrieval returns, and cancellable providers receive a linked timeout token.
- Corrected `candidateLimit` documentation to describe the implemented total per-token limit across semantic kinds.
- Renamed `GroundingInterpretation.Confidence` to `InterpretationScore` to make its heuristic ranking semantics explicit.
- Clarified that ambiguity is based on score separation within the configured ambiguity margin rather than a literal tie.
- Clarified that alias `Weight` is application-declared evidence weight, not confidence or priority.
- Documented that `CompetingInterpretations` is internal semantic metadata and should be projected safely before exposure to untrusted callers.
- Corrected the advanced Supply Chain weighted-alias test so it asserts only the semantic identity that actually participated in lexical grounding.

- Restored deterministic alias/synonym grounding for generated semantic contracts.
- Canonical semantic identity is independent of caller wording, so a declared alias resolves to the same interpretation as its canonical name.
- Retrieval representations of the same stable semantic identity no longer create false ambiguity during grounding.
- Added a bounded compact-name fallback for multi-word canonical names such as `purchase order` when token-by-token lexical retrieval does not produce a candidate.
- Advanced Supply Chain grounding coverage explicitly exercises the README case:
  - `purchase orders` / `buys` → `PurchaseOrder`
  - `supplier` / `seller` → `Supplier`
- Added optional alias evidence weights (1–100) for entity, field, and relationship aliases, with `AliasWeightEvidenceGate` for thresholded, fail-closed evidence evaluation that never grants authorization.

### Documentation

- Updated the root README to explain the canonical request and its alias-matched paraphrase layer by layer.
- Added a concrete PlantUML source and matching SVG for the alias-matched Supply Chain execution path under `docs/assets/`.
- Documented that alias matching changes vocabulary, not authority: retrieval remains discovery, while authorization remains application-controlled.

### Release

- Version: `2.0.1`
- Target framework: `.NET 9`
- License: MIT

- Java parity: added Runtime plan-approval E2E tests covering successful approved execution, semantic-version tampering, and plan-fingerprint tampering.

## 2026-12-10 — YAML-generated API request contracts

- Added YAML-owned CRM and ERP request DTO declarations and generated C# / Java request records.
- Generated combined and package-specific JSON Schema validation metadata, including requiredness, nullability, formats, enum values, length/range constraints and nested array items.
- Added deterministic generation checks and JSON Schema meta-validation to the enterprise validation pipeline.
- Existing application validation and host-derived tenant security remain unchanged; generated schemas are not yet enforced as an HTTP middleware boundary.

## 2026-12-10 — Declarative migration inventory and schema drift foundation

- Catalogued CRM PostgreSQL, CRM SQL Server/EF Core and ERP PostgreSQL migration streams in `database-migrations.yaml`, preserving migration IDs and original source files.
- Added SHA-256 migration fingerprints and generated expected schema metadata from entity/persistence YAML.
- Added an offline schema drift comparator and regression tests. Live provider introspection and database-backed CI remain outstanding.

## 2026-12-10 — Database schema introspection (checkpoint 24)

- Added read-only PostgreSQL and SQL Server schema introspection adapters that export normalized database snapshots for drift verification.
- Expanded drift detection to include unexpected schema objects and index definition changes.
- Documented optional drivers, environment-based connection configuration and the outstanding CRM PostgreSQL persistence-model gap.


## 2026-12-10 — Temporal integration routing generated from integration YAML (checkpoint 25)

- Declared workflow task queues, input contracts, deterministic workflow ID templates, idempotency keys, child workflow hand-offs, fulfilment event signals and ERP projection routes in CRM/ERP `integrations.yaml`.
- Fixed the customer-to-cash integration reference to the registered `CustomerToCashWorkflow`.
- Added a compiler/validator that checks workflow registration, queue/input parity with workflow plans, child references, tenant/idempotency key coverage, event signal payloads and parent signal compatibility.
- Generated a normalized Temporal integration IR and shared C#/Java names/constants; wired the CRM starter, C# workflow signals, Java workflow interfaces, ERP outbox relay and projection activity routing to the generated declarations.
- Added regression and generation drift checks. Full SDK-backed Temporal and host tests remain pending the .NET 10 / Maven/JDK 27 toolchains.

## 2026-12-10 — Semantic model and stitching unified (checkpoint 26)

- Same-domain stitch links now come directly from each domain's YAML relationship metadata, including join fields and cardinality; hidden/non-readable relationship endpoints are not published to orchestration.
- The semantic composition now declares only cross-domain correlations and concepts. Correlation cardinality is checked against integration YAML.
- Added matching C# and Java composition readers and concept-to-`ExecutionGraph` compilation in `WorkflowModel`.
- Updated both OrderToCash model factories so `customer-order-fulfilment` is compiled from the generated semantic concept and executed by the existing `StitchSession`; removed duplicate handwritten relationship paths.
- Connected the open-intent vocabulary and composer to the same relationship metadata, aligning `LexicalGrounder` / `IntentComposer` with the fluent model stitching path.
- Verification: enterprise validation and semantic tests passed; Java 21 workflow conformance passed (89/0, plus 43 evidence checks); model-to-stitch smoke test passed. Maven Temporal SDK and .NET 10 tests remain pending toolchain availability.


## 2026-12-10 — Open-intent relationship graph bridge (checkpoint 27)

- Added `IntentPlanGraphCompiler` to compile the relationship-backed subset of `OpenIntent.Plan` into the shared `ExecutionGraph` and `StitchSession` model.
- Uses the same YAML-derived local relationships and composition-owned cross-domain links; validates that `$map` bindings exactly match the published join fields.
- Preserves root input bindings, selected fields, literal filters and take limits. Unsupported `$single`, scalar fragment bindings and non-relationship shapes return an explicit fallback reason and remain on `IntentStitcher`.
- Added regression coverage and documented that the two orchestration executors are not yet fully unified.


## 2026-12-10 — Intent and semantic concept parity (checkpoint 28)

- Added a parity regression test that composes an unordered multi-domain inbound request with `IntentComposer`, compiles the relationship-backed plan into `ExecutionGraph`, and compares its shared topology, relationship names, join-field selections and trusted subject filter with the YAML-generated semantic concept graph.
- Added direct comparison of the actual `LexicalGrounder` five-fragment plan with the concept graph, including selected fields and the trusted CRM customer selection. The graph bridge continues to reject `$single` and `$first` rather than changing their semantics; these plans stay on `IntentStitcher`.
- Full JUnit/Temporal SDK execution remains pending Maven and Temporal dependencies.


## 2026-12-10 — Stitch executor behavioural guardrails (checkpoint 29)

- Added Java regression tests for null-key fan-out skipping, duplicate numeric join-key deduplication and terminal failed-read evidence in `StitchSession`.
- Confirmed existing conformance coverage for empty fan-out, key limits, numeric key normalization, authorization denial, failed-read refusal and evidence tamper detection.
- Enterprise validation passed; Java workflow conformance passed (89 cases, 0 failed; 43 evidence cases, 0 failed). Maven/Temporal SDK and .NET 10 suites remain pending.

## 2026-12-11 — Temporal semantic subworkflow dispatch (checkpoint 30)

- Added C# and Java Temporal parent workflows that execute compiled semantic plans as dependency-wave child workflows routed to trusted domain task queues.
- Added a generic domain child workflow and `foundgine.subworkflow.execute` activity contract. Domain hosts supply mandatory authorization and execution implementations.
- Pinned each invocation to the selected domain metadata version/fingerprint and subworkflow/service references; validate the returned activity metadata envelope before accepting results.
- Added typed Evidence propagation between dependent subworkflows. Only a matching declared Evidence name/version crosses an edge; undeclared or ambiguous values fail closed.
- Added C# and Java domain-worker registration helpers, Temporal regression tests and implementation documentation.
Domain-specific executors remain host implementations and are not fabricated by the generic adapter.

## WIP19 — compiled semantic workflow execution

- Added generated workflow input Evidence and model-field binding support, including compiler validation and Service/Workflow contract identity checks.
- Bound the supplier risk review's input `supplierName` to the root Supplier.Name filter.
- Added C# and Java generated semantic workflow catalog/execution contracts with authorization, dependency-wave execution, relationship-key propagation and result-shape limits.
- Added platform and Java regression coverage; .NET execution remains pending in this environment.
- Generated plans now include hidden relationship `joinFields` separately from public `select` fields; runtime validates these projections so relationship joins do not depend on callers exposing internal join keys.
- Verification: 113 platform tests + 75 subtests passed across isolated test groups; Java 21 workflow compilation and regressions passed; 86 stitching conformance cases passed. The monolithic platform suite timed out at approximately 70%; .NET and Maven builds were unavailable.
