# Compiled semantic workflow execution

The platform compiler emits `generated/workflows/workflow-mappings.v1.json`. This is the executable plan for a YAML `Workflow`; it is not a second workflow engine and it does not replace Temporal. The Temporal domain activity is the execution boundary, while the compiled plan determines which semantic operations the domain activity must request from Foundgine.

## Input Evidence is part of the plan

A workflow may declare an input Evidence reference:

```yaml
spec:
  input: { name: supplier-risk-review-request, version: 1.0.0 }
```

A step may bind a readable model field to one of those Evidence fields:

```yaml
steps:
  - id: supplier
    operation: read
    model: Supplier@v1
    capability: query
    where:
      Name: { input: supplierName }
```

The compiler verifies the Evidence contract, the model field, and the input Evidence field. A workflow-backed Service must declare the same input Evidence reference as its Workflow. The generated mapping records the contract and the compiled `inputBindings`; callers cannot add or replace filters at runtime.

## Runtime contract

`CompiledSemanticWorkflowCatalog` (C#) and `CompiledSemanticWorkflow.Catalog` (Java) load the generated mapping once at worker startup. `CompiledSemanticWorkflowExecutor` executes the declared dependency waves through two host-owned ports:

- step authorization re-checks the generated step's required claims against the host-created security-context reference;
- operation execution resolves the compiler-selected integration, adapter, provider, model, capability and operation through the existing Foundgine runtime/provider boundary.

The executor binds declared input Evidence fields, extracts relationship parent keys from completed dependency results, enforces the maximum `IN` key count, and validates selected fields, compiler-generated hidden join fields and result row limits. The compiler adds relationship source/target join fields to `joinFields` even when they are not public `select` fields, so providers can perform joins without exposing those fields as part of the selected business projection. A child step with no parent keys is skipped rather than issuing an unbounded read. Independent steps in a wave can execute concurrently; dependencies are only visible to later waves.

The runtime deliberately does not implement a new database adapter or infer a filter from natural-language text. The host operation port must invoke the existing Foundgine semantic operation pipeline, including tenant scoping and provider conformance. It must not translate the generated plan into raw SQL or bypass authorization.

## Supply-chain example

`supplier-risk-review` now declares `supplier-risk-review-request@1.0.0` and binds `supplierName` to `Supplier.Name`. The resulting plan filters the root supplier read before traversing certifications, incidents, purchase orders, order lines and shipments. The Service and Workflow input contracts are checked for exact identity/version equality.

The workflow output Evidence projection remains a host-owned responsibility: the generated mapping returns typed step rows, while the domain's Service result projector must construct and validate the declared business result Evidence. This keeps business aggregation explicit rather than inventing risk scores or counts in a generic runtime.

## Foundgine runtime binding (operation port)

`Foundgine.Workflow.Runtime` (C#) and `foundgine-workflow-runtime` (Java, package `com.foundgine.workflow.runtime`) are the standard implementation of the operation port. Domain workers reference them; Workflow contracts and stitching primitives are included in `Foundgine.Core` / `foundgine-core`; runtime binding remains in `Foundgine.Workflow.Runtime` / `foundgine-workflow-runtime`.

`FoundgineSemanticWorkflowOperationExecutor` turns each compiled step into a provider-neutral `ReadIntent` and runs it with `IFoundgineExecutor`, so semantic name resolution, authorization (row filters, field rules, claim scopes), planning, model-version isolation and the configured provider adapter apply exactly as for any other Foundgine read. No SQL is written by the binding.

- Input bindings become `EQ` filters; relationship parent keys become one `IN` filter on the child join field (at most 50 keys, no nulls). A relationship step with no parent keys reads nothing.
- The read selects the step's `select` fields plus its hidden `joinFields`, is ordered by the entity identity, and asks for one row more than the 200-row cap, so an oversized result fails in the generic executor instead of being silently truncated.
- Rows are mapped back by semantic identity (cell entity and field ids, lowest node id), never by provider column names, and keyed by the names the compiled step declared. A missing value fails the step.

Fail-closed checks, all before the security-context reference is resolved:

1. only `read/query` steps are accepted; other operations are rejected, never guessed;
2. the step's integration, adapter and provider must match a binding the host declared (`FoundgineWorkflowIntegrationBinding` / `IntegrationBinding`);
3. the `@label` release must be one the worker serves;
4. the entity and every selected field must exist in that semantic model (model class name first, then the simple name; aliases are never used).

The opaque reference is then resolved through `IFoundgineWorkflowSecurityContextResolver` (C#) / `SecurityContextResolver` (Java) into the trusted `SecurityExecutionContext` and `ExecutionContext` (tenant and similar values). A missing reference, a resolver that throws, or a resolver that returns null denies the step (`UnauthorizedAccessException` in C#, `SecurityException` in Java).

Engines:

- versioned hosts (a model catalogue plus a versioned runtime catalogue) resolve the step's `@label` through the runtime catalogue and hold a runtime lease for the step, so a release being retired drains in-flight steps first, and retiring or retired releases fail closed;
- single-model hosts serve one engine and one release; a step for any other release is rejected, and a configured label that contradicts the model's own release label is rejected at startup.

Registration: `services.AddFoundgineCompiledWorkflows(catalog, bindings, singleModel, label)` in C#; `FoundgineCompiledWorkflows.addFoundgineCompiledWorkflows(services, catalog, bindings, singleModel, label)` on a `FoundgineServiceRegistry` in Java, which also registers the `FoundgineCompiledWorkflows` runner (it uses a registered `Executor` for parallel waves, or the common pool). Both require a step authorizer and a security-context resolver from the host.

The generic executor passes the security-context reference to the operation port (`SemanticWorkflowOperationCall.SecurityContextReference` / `OperationCall.securityContextReference()`) and checks that hidden join fields come back in every row.

Tests: `src/csharp/tests/Foundgine.E2E.Tests/CompiledSemanticWorkflowRuntimeBindingTests.cs` and `src/java/foundgine-workflow-runtime/src/test/java/com/foundgine/workflow/runtime/CompiledSemanticWorkflowRuntimeBindingTest.java` run a real `FoundgineEngine` with the in-memory provider.
