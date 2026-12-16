# Open Intent, mutations and business services

## Consumer contract

Consumers submit the business request, not Foundgine's internal semantic representation:

```json
{ "intent": "Change the safety stock of product ABC-123 to 50" }
```

The public request does not require entity names, field paths, operation names, integration names, provider names, contract versions, or a caller-authored execution plan. Authentication and tenant context come from the trusted host boundary, never from intent text.

## Intent interpretation

Intent interpretation is a compiler stage, not a protocol adapter responsibility. It must produce a typed, provider-neutral interpretation with:

- intent class: read, create, update, delete, domain service, or long-running process;
- target concepts and identity evidence;
- requested field/value changes or read projection/filter/order;
- business preconditions and constraints;
- candidate semantic contracts and versions;
- confidence, provenance and unresolved ambiguities.

The interpretation stage may use a configured model/inference provider, but the provider's output is untrusted candidate meaning. Foundgine validates and grounds it against its compiled semantic contracts and graph. It must not invent fields, relationships, writable operations, identities, or capabilities.

For the example above, an internal candidate mutation could be represented as:

```json
{
  "kind": "update",
  "target": { "entity": "Product", "identity": { "sku": "ABC-123" } },
  "changes": { "safetyStock": 50 }
}
```

This is an internal intermediate representation, not a public request schema. The mutation compiler then validates target cardinality, identity resolution, field mutability, type/constraints, relationship effects, version compatibility, authorization, tenant scope, concurrency and mutation safety before lowering to the existing mutation IR/provider pipeline. Ambiguous targets, missing values, multiple plausible operations, or unsafe bulk scope must stop for clarification; no partial/best-effort interpretation may execute.

Create/update/delete/upsert and multi-entity mutation graphs should converge on the existing `SemanticMutationOperationGraph` / `SemanticMutationPlan` and execution mutation IR. Do not create a second mutation execution engine for natural language.

## Services are first-class business capabilities

A Service represents a reusable business operation whose meaning is discoverable from natural-language intent. Examples include placing an order, approving a purchase order, processing a return, replenishing inventory, calculating a quotation, releasing a shipment, and settling an invoice.

A Service is not an API endpoint and not synonymous with a Workflow:

- A simple entity change is a mutation.
- A Service is a named business capability that can contain validation, domain rules, multiple reads/writes, calculations and calls to existing application logic.
- A Workflow is durable orchestration of activities/tasks, including dependencies, retries, timeouts, signals and compensation.
- A Service may be implemented by a host-owned service handler for complex synchronous/domain logic, or by a compiled Workflow for long-running orchestration.

The YAML Service contract declares its description, intent examples/terms, versioned typed input/output Evidence references, required capabilities/claims and implementation binding. Evidence definitions are independently versioned and compiled; unresolved Evidence references are rejected. Intent examples help vocabulary discovery and ranking; they are not an allow-list. Foundgine must also infer paraphrases and related intent from the service meaning and semantic model.

Example host service:

```yaml
apiVersion: foundgine.io/v1
kind: Service
metadata:
  name: inventory-replenishment
  version: 1.0.0
spec:
  description: Calculate replenishment needs and coordinate inventory restoration.
  intent:
    examples:
      - Replenish products below safety stock.
      - Reorder inventory for the warehouse based on demand.
  input: { name: inventory-replenishment-request, version: 1.0.0 }
  output: { name: inventory-replenishment-result, version: 1.0.0 }
  capabilities: [query, mutation, transaction]
  requiredClaims: [supplychain.inventory.replenish]
  implementation:
    type: host
    handler: Foundgine.SupplyChain.Services.InventoryReplenishmentService
```

For a host service with typed `input` and `output`, code generation emits only the boundary: `I<Name>Handler` in C# and `<Name>Handler` in Java, next to the typed Evidence. The implementation, with its rules, transaction and authorization, is hand-written application code and is never generated or described in YAML. `handler` is a logical name. See `codegen/input/high-assurance-banking` (`transfer-funds`).

Example workflow-backed service:

```yaml
apiVersion: foundgine.io/v1
kind: Service
metadata:
  name: supplier-risk-review
  version: 1.0.0
spec:
  description: Review supplier certifications, incidents, purchase orders and shipments.
  intent:
    examples:
      - Assess the risk of supplier Northwind Components.
      - Review a supplier's compliance and fulfilment risk.
  input: { name: supplier-risk-review-request, version: 1.0.0 }
  output: { name: supplier-risk-review-result, version: 1.0.0 }
  capabilities: [query]
  implementation:
    type: workflow
    workflow: supplier-risk-review
```

## Runtime safeguards

- The inference stage proposes; semantic grounding and compilation decide what is valid.
- Authorization is evaluated after grounding and again at the mutation/service execution boundary as required by the existing security pipeline.
- Version selection is internal and deterministic. A running workflow pins the contract fingerprints it was compiled against; it cannot silently upgrade mid-flight.
- A Service's declared capabilities are an upper bound, not a grant. The caller must independently hold the required permissions.
- Host handlers remain responsible for application-specific domain invariants and transactional boundaries. Foundgine validates declared contracts and enforces its execution/security boundary.
- Workflow-backed Services dispatch to Temporal through the existing adapter; Foundgine does not implement a competing durable workflow engine.
