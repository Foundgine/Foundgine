# Cross-language scope

The Advanced sample deliberately distinguishes shared semantic capabilities from language-specific demonstrations.

## C#-only demonstrations

The following remain C#-only in this release; Java equivalents are not implied and are not required for parity:

- **Agent integration** — the .NET agent host and its framework-specific integration are an optional consumer of the semantic boundary.
- **Benchmark projects** — the C# benchmark harnesses and their measured reports are independent evidence for those .NET implementations. They are not Java performance claims.
- **Database project** — the standalone C# database/EF Core demonstration is a persistence integration example, not a required second implementation of the Java JPA sample.

These are intentionally documented as C#-only rather than ported as superficial placeholders. Shared semantic contracts, authorization invariants, mutation lifecycle behavior, and retrieval capability declarations should still be tested in both languages where the implementation supports them.

## Shared requirements and contract ownership

The Advanced C# and Java samples use one shared root contract and its included fragments: [`advanced.yaml`](../../../../codegen/input/supply-chain/definitions/advanced.yaml). C# embeds the shared definitions tree; the Java Maven build maps that same file to `/foundgine/advanced.yaml`. Do not add a Java-local copy. The YAML pipeline enforces the resource mapping and checks that the 17 C# and Java persistence table declarations match the YAML inventory.

Both implementations are expected to satisfy the same semantic and execution requirements:

- The same 17 logical entities, weighted entity and relationship aliases, direct relationships, explicit join keys, and Product v1/v2 selection.
- The same field-level refinements where the model declares them: `State`, `TradingName`, `DueDate`, `PartNumber`, Product SKU and safety-stock constraints, Product category capabilities, and ProductComponent quantity constraints.
- The same relationship traversals, event markers, tenant predicates, warehouse claim scopes, role grants, restricted fields, and named `inventory.reconcile` evidence requirements.
- Equivalent `place_order` / `cancel_order` mutation boundaries, authorization-before-execution, idempotency and replay handling, plus retrieval capability declarations and tests.

The parity gate is backed by the C# and Java YAML configuration tests, fluent-configuration coverage tests, authorization tests, mutation parity tests, retrieval capability tests and the shared YAML pipeline. The exact transport, framework and persistence APIs remain idiomatic to each language; that is not permission for the business or authorization requirements to drift.

## Mutation boundary

The C# semantic API exposes `foundgine_mutation` over MCP and `foundgineMutation` over GraphQL. Both adapters call the same application-owned `SupplyChainMutationDispatcher`; neither adapter implements its own authorization or execution path. The dispatcher resolves the authenticated host principal, enforces tenant and role boundaries, validates the command shape, and runs writes through `FoundgineMutationEngine` with approval required, which calls the typed `PlaceOrderService` / `CancelOrderService` operations.

Supported lifecycle modes are `dry_run`, `approve` and `execute_approved`; `execute` is refused, and the approver cannot execute. Approval handles are opaque, short-lived, single-use, and bound to the approver, tenant, role, tool, and the planned request fingerprint. Receipts and audit entries carry correlation IDs. The sample's mutation store and approval store are in-memory teaching fixtures; production applications must provide durable transactional persistence, durable replay protection, and an audit sink appropriate to their deployment.

## Verification

- C# mutation lifecycle and adapter tests: `Semantic/Tests/MutationLifecycleTests.cs` and `Semantic/Tests/MutationTransportAdapterTests.cs`.
- C# retrieval capability and provider tests: `Semantic/Tests/Retrieval/`.
- Java retrieval capability parity: `src/java/samples/foundgine-supply-chain-advanced-yaml/src/test/java/com/foundgine/samples/supplychain/advanced/yaml/SupplyChainRetrievalCapabilityParityTest.java` and the related provider retrieval tests.

Run the .NET 10 and Java 27 test commands from the repository's `AGENTS.md`. A source-level test or a test in the other language is not a substitute for executing the relevant build.
