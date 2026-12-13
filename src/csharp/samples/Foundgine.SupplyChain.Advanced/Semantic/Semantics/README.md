# Supply Chain semantic boundary

## Where each concern is configured

The domain types in `Domain/Domain.cs` are plain records with no Foundgine reference. The YAML definitions own the semantic contract and authorization policy. Generated typed adapters materialize metadata that belongs to Foundgine.Core.Semantic (dimensions, events and alias thresholds); handwritten host configuration is limited to persistence, identity maps, physical connections and application traversals:

| Concern | File |
| --- | --- |
| Entity names, aliases, field aliases, constraints, capabilities and direct semantic relationships | `codegen/samples/supply-chain/definitions/supply-chain/advanced/models/*.yaml` (compiled into the semantic overlay) |
| Dimensions, event markers, alias thresholds | `codegen/samples/supply-chain/definitions/supply-chain/advanced/models/*.yaml`, emitted into `SupplyChainSemanticConfiguration.g.cs` for C# and Java by `scripts/generate-supply-chain-semantic-config.py` |
| Persistence tables, keys and indexes | `Configuration/<Entity>Configuration.cs` (provider/host mapping only) |
| Model member to storage member | none to write: the records are also the storage shape, so each entity file ends with `.IdentityMap<T>()` |
| Relationship to physical foreign key | inferred from member names; `SupplyChainConnections.cs` only lists the Product/ProductComponent relationships it cannot infer |
| Model-to-entity connection, field maps, conversions and connection authorization | `SupplyChainModelConnections.cs` |
| Shared role grants, actor claim binding, row filters, claim scopes, field/relationship permissions and named capabilities | `codegen/samples/supply-chain/definitions/supply-chain/advanced/authorization.yaml`, generated into `SupplyChainAuthorizationConfiguration.g.cs` by `scripts/generate-supply-chain-authorization.py` |
| Host-side client-claim validation | `SupplyChainAuthorizationConfiguration.cs` (`ClaimSchemaBuilder`) |
| Registration | `SupplyChainModel.cs` |

`new SupplyChainModel().Build()` validates the whole set, compiles the selected YAML semantic overlay and returns the metadata registry that `SupplyChainSemanticModel` starts from. The authorization source is YAML-first: shared role grants, actor bindings, row filters, entity claim scopes, field/relationship grants and evidence requirements are generated into the fluent runtime adapter. Client-claim validation remains host-owned because it validates transport claims before they enter the trusted principal. The generated `SupplyChainAuthorization` and `GeneratedSupplyChainAuthorizationDeclaration` types are partial so an application can add overloads/helpers without editing generated output. The generated `Claims` group includes actor, scope, read-only and capability-evidence keys; transport-only keys such as `max_rows` and `not_after` remain declared alongside the host-side claim validators in `SupplyChainAuthorizationConfiguration.cs`. Prefer model overlays for changing role grants; keep authentication and client-claim validation at the host boundary. Identities are now derived from names (entity and field ids from semantic names, column ids from table and column name), so the explicit numeric ids the attributes used to carry are gone.

`SupplyChainModelConnections.cs` shows the model-to-entity side: `PurchaseOrder.SupplierId` connects to the `Supplier` entity, maps `SupplierId` to `Id`, and carries a tenant authorization predicate (`(context, supplier) => context.TenantId == supplier.TenantId`) that is read from the expression tree. A type conversion is a third argument to `Maps(...)`, for example `.Maps(x => x.Code, e => e.CodeNumber, int.Parse)`; see `Foundgine.Core/Semantic/Configuration/README.md`.

`Product` and `ProductComponent` are related three ways (`components`, `usedInComponents`, `componentProduct`), so the two connections between them name the navigation they configure.

This sample deliberately separates four concerns:

- **Metadata** — structural truth: entities, fields, keys, storage names and direct relationships.
- **Semantics** — application meaning: logical traversals such as `Product.shipments`.
- **Authorization** — who may exercise the discovered semantic surface.
- **Intent** — what the caller asks Foundgine to do.

`SupplyChainSemanticModel` starts from `SemanticModelBuilder.FromMetadata(...)`. It must not recreate structural entities or relationship IDs.

Generated numeric identities remain internal metadata implementation details. Application semantic configuration uses logical names and resolves them against the discovered graph.

## Security proving-ground traversals

The sample exposes two application-level logical traversals:

- `Product.shipments` — `purchaseOrderLines -> purchaseOrder -> shipments`.
- `Product.supplierIncidents` — `purchaseOrderLines -> purchaseOrder -> supplier -> incidents`.

The second traversal is intentionally adversarial: capability discovery must suppress it when any intermediate entity or relationship is not readable. This demonstrates that logical traversal discovery is a security-aware projection of the complete semantic path, not a shortcut around authorization.
