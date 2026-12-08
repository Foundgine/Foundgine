# Foundgine workflow metadata and stitching

This module compiles workflow-domain metadata and stitching plans from the shared Foundgine model. Its Supply Chain model uses the same YAML-first semantic topology as the standalone C# Advanced sample.

One YAML-backed Fluent `FoundgineModel`, two compiled outputs:

| | Domain API | Temporal workflow |
|---|---|---|
| Built by | `model.Build()` (existing) | `WorkflowMetadataCompiler` (new) |
| Object | `MetadataRegistry` | `WorkflowDomainMetadata` + `WorkflowLink` |
| Holds | tables, columns, CLR types, YAML integration metadata and semantic overlays | entities, readable fields, keys, relationships, claim scopes, task queue |
| Used for | query execution | planning and stitching domain responses |

No semantic topology is authored twice. The workflow metadata generator and compiler checks reference the canonical C# Advanced sample project directly; they do not maintain an enterprise copy of the Supply Chain model or YAML. The Advanced project's single root `supply-chain.yaml` is embedded by C# and mapped into Java's Maven classpath. The workflow compiler consumes the model's semantic overlay and Core `IntegrationMetadata` to produce its separate workflow projection. Fluent configuration remains for field constraints/capabilities, authorization, identity maps and persistence details. The CRM model files, YAML loader and embedded `crm.yaml` are linked into the generator so it compiles the same YAML-backed CRM metadata used by the API host.

## Projects
- `src/csharp/Foundgine.Workflow`: what a worker references. Metadata, `WorkflowModel.Compose`, `VocabularyContract`, planning (`From/Include/ThenInclude/Build`), `StitchSession`. No dependency on Core, Runtime, EF or Temporal.
- `src/csharp/Foundgine.Workflow.Compilation`: build time. `WorkflowMetadataCompiler`, `DomainTopology`, `WorkflowMetadataEmitter`.
- `tools/GenerateWorkflowMetadata`: compiles the CRM and Supply Chain models into `foundgine/generated/*.g.cs` and `*.workflow-model.v1.json`; run it with `dotnet run --project src/enterprise/foundgine/tools/GenerateWorkflowMetadata -- src/enterprise`, adding `--check` when comparing against committed generated output.
- `samples/OrderToCash`: CRM (generated) plus ERP (published vocabulary) joined by four links; `CustomerFulfilment` is the plan.
- `tests/Foundgine.Workflow.Checks`: console checks with fake domains.

## Usage
```csharp
// Several domains over one configuration: who owns what. A relationship whose ends have different owners becomes a link.
var topology = new DomainTopology().Domain("inventory", "inventory", "TenantId", typeof(Warehouse), typeof(InventoryLot))
                                   .Domain("procurement", "procurement", "TenantId", typeof(Supplier));
var compiled = WorkflowMetadataCompiler.Compile(new SupplyChainModel(), topology, role: "Analyst");

// In the workflow (pure, deterministic):
var graph = model.From("crm", "Customer").Where("Id", 7).Include("erpCustomer").ThenInclude("orders").Build();
var session = new StitchSession(model, graph);
while (!session.IsComplete)
    foreach (var read in session.Next())
        session.Accept(read, await RunActivity(read.TaskQueue, read.ToIntent()));   // I/O lives here, not in Foundgine.Workflow
var result = session.Result();   // rows with children under the link names; result.Truncated lists full reads
```

## Limits and rules
- At most 8 reads per plan, 20 fields, 10 filters, IN lists of 50, take 1 to 200 (the domains' open-intent grammar).
- The tenant field is never filterable; each domain adds the tenant itself. Claim scopes are recorded in the metadata so the owning domain can require them.
- A parent key is only ever bound as a whole value into a filter, never into text.
- Planning and stitching are pure, so replay sees what the first execution saw as long as the compiled-in metadata does not change.

## Java and C# parity

`src/java/foundgine-workflow` is the Java counterpart of `Foundgine.Workflow`: the same metadata records, `WorkflowModel.compose`, `model.from(...)` plans, `StitchSession` and vocabulary reader, with no dependencies, so a Java Temporal workflow can use it in place of `composition.v1.json`.

Both languages run **`conformance/workflow-stitching.v1.json`**: 23 plan cases (graphs and every validation message), 12 stitch cases (each wave of reads, the bound filters, the nested result, truncation, numeric keys across representations, the 50-key limit and every rejected answer), 5 model cases and 3 vocabulary cases. A case passes when the canonical JSON of the implementation's output equals the fixture's expectation. `scripts/workflow-conformance.sh` runs both runners and diffs their output, including a SHA-256 of what each reads from the real vocabularies and the generated models.

A model travels between languages as a `foundgine.workflow-model.v1` document. `GenerateWorkflowMetadata` writes `generated/*.workflow-model.v1.json` next to the `.g.cs` files; Java reads them with `WorkflowModelJson.read`, C# with `WorkflowModelJson.Read`.

Differences that remain by design:

- An IN filter is an array in C# (`object[]`) and a `List` in Java.
- JSON numbers are `decimal` in C# (28 digits) and `BigDecimal` in Java (unbounded). The fixture stays inside both.
- Text of an invalid-JSON error differs; the shape errors of a valid document are the same in both.
