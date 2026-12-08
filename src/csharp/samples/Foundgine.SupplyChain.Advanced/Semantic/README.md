# Foundgine Supply Chain semantic boundary

This sample deliberately separates four concerns:

- **Metadata** — structural truth: entities, fields, keys, storage names and direct relationships.
- **Semantics** — application meaning: logical traversals such as `Product.shipments`.
- **Authorization** — who may exercise the discovered semantic surface.
- **Intent** — what the caller asks Foundgine to do.

Semantic authoring supports both model-independent declarations and optional strongly typed property selectors. The semantic intent surface is not constrained by a CLR model.

`SupplyChainSemanticModel` is generated from `SupplyChainModel` because that class is marked `[FoundgineGeneratedFacade]`. Aliases, constraints, capabilities and logical traversals are ordinary configuration (`Semantic<T>(...)` and `Traversal(...)` in `Semantics/Configuration`). The same attribute generates `SupplyChainAuthorization` and typed navigation such as `FoundgineAuthorizationModel.Supplier.SupplierIncidents`.

Generated numeric identities remain internal metadata implementation details. Application semantic configuration uses logical names and resolves them against the discovered graph.

## Security proving-ground traversals

The sample exposes two application-level logical traversals:

- `Product.shipments` — `purchaseOrderLines -> purchaseOrder -> shipments`.
- `Product.supplierIncidents` — `purchaseOrderLines -> purchaseOrder -> supplier -> incidents`.

The second traversal is intentionally adversarial: capability discovery must suppress it when any intermediate entity or relationship is not readable. This demonstrates that logical traversal discovery is a security-aware projection of the complete semantic path, not a shortcut around authorization.

## Fluent semantic configuration

The sample has one semantic source of truth: the fluent configuration classes under
`Semantics/Configuration`. The generated `SupplyChainSemanticModel` is built from
that configuration and the discovered metadata graph. There is no parallel
`ManualSupplyChainSemanticModel`; semantic consumers and tests use the generated
model so the sample cannot drift between handwritten and configured definitions.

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
