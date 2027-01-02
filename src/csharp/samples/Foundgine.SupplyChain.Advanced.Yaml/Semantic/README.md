# Foundgine Supply Chain semantic boundary

This sample deliberately separates four concerns:

- **Metadata** — structural truth: entities, fields, keys, storage names and direct relationships.
- **Semantics** — application meaning: logical traversals such as `Product.shipments`.
- **Authorization** — who may exercise the discovered semantic surface.
- **Intent** — what the caller asks Foundgine to do.

Semantic authoring supports both model-independent declarations and optional strongly typed property selectors. The semantic intent surface is not constrained by a CLR model.

`SupplyChainSemanticModel` is generated from `SupplyChainModel` because that class is marked `[FoundgineGeneratedFacade]`. The YAML contract at `../../../../samples/supply-chain/definitions/advanced.yaml` owns weighted entity/relationship aliases, direct semantic relationships with explicit join-key properties and the provider-neutral DB source inventory. The YAML compiler materializes a semantic overlay and composes it into the ordinary metadata registry. The YAML semantic compiler materializes fields, aliases, dimensions, event markers, alias thresholds, constraints, capabilities and direct relationships directly. No parallel generated semantic projection is maintained. Handwritten configuration retains logical traversals, persistence mappings, identity maps and host-only connections. The same attribute generates `SupplyChainAuthorization` and typed navigation such as `SupplyChainSemanticModel.Relationship("Supplier", "incidents")`.

Generated numeric identities remain internal metadata implementation details. Application semantic configuration uses logical names and resolves them against the discovered graph.

## Security proving-ground traversals

The sample exposes two application-level logical traversals:

- `Product.shipments` — `purchaseOrderLines -> purchaseOrder -> shipments`.
- `Product.supplierIncidents` — `purchaseOrderLines -> purchaseOrder -> supplier -> incidents`.

The second traversal is intentionally adversarial: capability discovery must suppress it when any intermediate entity or relationship is not readable. This demonstrates that logical traversal discovery is a security-aware projection of the complete semantic path, not a shortcut around authorization.

## YAML-first semantic topology

`../../../../samples/supply-chain/definitions/advanced.yaml` is the shared contract for the 17 logical
entities, their entity aliases, direct relationships and DB source declarations. The
C# host supplies CLR identity-type bindings for its value-object keys (for example
`ProductId`) before the YAML semantic overlay is composed into `MetadataRegistry`.
Product v1/v2 is selected explicitly from the YAML document, including the `Goods`
alias only in v2.

The YAML model files now own dimensions, event declarations, field aliases and weights, field constraints and capabilities. A generated typed adapter projects dimensions, events and alias thresholds into `Foundgine.Core.Semantic`; logical multi-hop traversals, authorization, physical persistence mapping and host identity maps remain in their respective host configuration layers. There is no second runtime or duplicated execution
engine: both inputs compose into the existing Foundgine metadata/semantic pipeline.

The model-independent `SemanticModelBuilder` API remains covered separately by a
small test for untyped semantic entities.

## Weighted lexical evidence

The generated semantic contract also carries optional alias weights. In the
Supply Chain domain, entity, field, and relationship aliases are weighted
directly on the AOT declarations. `AliasWeightEvidenceGate` applies them only
when the current request is actually being lexically grounded, and only when a
weighted alias participates in that grounding path. Scope is preserved: a field
weight of `50` is evidence for that field only, never for its containing entity.
If a model was already known with certainty during processing, model-level
evidence is treated as `100`, but that certainty does not inflate field or
relationship evidence. With no lexical grounding, the feature is inert.

The corresponding coverage is in `Tests/Grounding/SupplyChainAliasWeightTests.cs`,
including AOT propagation, entity/field/relationship scopes, known-model `100`,
no-lexical-grounding behavior, boundary values, invalid weights, unweighted
aliases, threshold violations, and frozen-contract preservation.

The corresponding coverage is in
`Tests/Grounding/SupplyChainAliasWeightTests.cs`, including AOT propagation,
entity/field/relationship aliases, boundary values, invalid values,
unweighted aliases, threshold violations, and frozen-contract preservation.

## YAML-first ownership

`codegen/input/supply-chain/definitions/advanced.yaml` and its included model, integration, authorization and asset files are the authoritative contract. The C# host compiles this contract and applies its semantic and integration metadata directly. Do not add parallel fluent semantic declarations or generated semantic projection classes. Keep C# only for behavior that cannot be expressed as declarative contract data: CLR/domain types, physical persistence and identity mapping, provider wiring, transport adapters, and application-specific mutation/workflow logic.
