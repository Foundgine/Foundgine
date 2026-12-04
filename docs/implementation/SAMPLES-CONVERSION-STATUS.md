# Samples and benchmarks conversion status

Goal: every Foundgine-side sample and benchmark uses the latest fluent configuration (`FoundgineModel`, fluent
`Authorization<TActor>`) with the EF Core provider (C#) or JPA provider (Java). Hot Chocolate / Spring baselines stay
untouched. Not built or run: the authoring sandbox has no `dotnet` or `mvn`; run `dotnet build` and `mvn -U clean verify`.

## Done
| Project | Change |
|---|---|
| C# `benchmarks/CoffeeBeanery.Performance/Foundgine.CoffeeBeanery.BenchmarkApi` | fluent authorization, lambda relationship grants need `<TEntity, TValue>` |
| C# `benchmarks/AgentEndToEnd/Fixtures/SupplyChain.Layered` | Attribute models, `[FoundgineModelEntityMap]` and source-generated `GeneratedSemanticModel`/`GeneratedMetadata` replaced by `SupplyChainModel : FoundgineModel` (semantic relationships, `FoundginePersistenceConfiguration` on the ERP rows, `FoundgineEntityMap` by convention, connections) and a `SupplyChainSemantics` handle class. Model and ERP row stay separate types. Entity names are now `Customer` etc. (were `CustomerERP`); `CatalogProduct` gained `SupplierId`/`CategoryId` so its many-to-one keys resolve. The AOT generator analyzer reference was dropped from the Domain csproj. The executor keeps `AllowAllSemanticAuthorizationPolicy`: the application capability layer is the authorization boundary. Not built. |
| C# `samples/Foundgine.SupplyChain.Advanced.Benchmark/MCP.Foundgine` | The 11 `[FoundgineEntity]` records are attribute-free; `OpenIntentModel : FoundgineModel` (inline `Semantic<T>`/`Persistence<T>`, `FoundgineIdentityEntityMap<T>`, one explicit `Product`/`Inventory` connection) replaces `GeneratedMetadata`, `GeneratedOrmMaps`, the alias overlay and the `MapClrTypes` reflection. Column names now follow the real schema from `Advanced/Database` (the attribute model used member names such as `Name`, `Status`). Both generator analyzer references were dropped. `SupplyChainSqlPlanCompiler` (unreferenced) is repointed. Host keeps `AllowAllSemanticAuthorizationPolicy`: access control is the signed warrant, with no claims principal to bind roles to. Not built. |
| Java `samples/foundgine-supply-chain` | `jpa/SupplyChainSemantics` used `GeneratedFoundgineMetadata`; it now uses `SupplyChainFoundgineModel.build()`. The orphaned `SupplyChainDomain.java` (16 unreferenced `@FoundgineEntity` records) is deleted. `@FoundgineOrmEntity` JPA generation is unchanged. Not built. |
| C# `benchmarks/SupplyChain.Performance/Foundgine.SupplyChain.BenchmarkApi` | Hand-written `WarrantSemanticAuthorizationPolicy` (allow-all plus a SalesOrder ownership predicate) replaced by `SupplyChainBenchmarkModel : SupplyChainModel`, which overlays the Keycloak roles (`sc-customer`, `sc-operator`, `sc-analyst`, `sc-manager`) and a `customer_id` claim on the starter's `SupplyChainActor`. Grants mirror `Foundgine:Keycloak:RoleGrants`. The policy is now deny-by-default. A missing or non-numeric `customer_id` yields a constant-false row predicate (regression tests: `SupplyChainWarrantAuthorizationTests`). The query executor's execution context now comes from `FoundgineAuthorizationModel.CreateExecutionContext`. The starter's `SupplyChainModel` is unsealed and `SupplyChainActor` gained `CustomerId`. Warrant verification and `BenchmarkGraphQL` are unchanged. Not built. |
| C# `benchmarks/AgentEndToEnd/Run4/MCP.Foundgine` | `AllowAllSemanticAuthorizationPolicy` replaced by fluent authorization (fixed benchmark principal) |

## Reviewed, no change needed
| Project | Why |
|---|---|
| C# `samples/Foundgine.SupplyChain.Advanced` | Already fluent: `SupplyChainAuthorization` is a narrowing-only adapter over `SupplyChainModel.BuildAuthorization()`. |
| C# `samples/Foundgine.SupplyChain` | Already fluent (`SupplyChainModel`, EF provider, identity maps). The `[FoundgineEntity]` hit was a doc comment. Its host keeps `AllowAllSemanticAuthorizationPolicy` because identity is an actor/token pair checked by `SupplyChainAuthorizer`, not a `ClaimsPrincipal`; the declared read-only roles cannot back a policy until a claims-based identity layer exists. |

## Remaining
None known for C#. Everything below is unbuilt and untested; see "Not built or run" at the top.

## Java: reviewed, already on the latest fluent + JPA shape
`foundgine-supply-chain` (`SupplyChainFoundgineModel`, `SupplyChainPolicy` is only a caller-restriction adapter over
`FoundgineAuthorization.buildAuthorization`), `foundgine-supply-chain-advanced` (`AdvancedJpaPolicy` and
`SupplyChainAuthorization` narrow only, all grants come from the fluent model), `foundgine-comparison/foundgine-shop`
(`ShopModel`, `ShopAuthorizationModel`; `ShopAuth.JwtSecurityContextProvider` is the explicit JWT adapter and stays),
`benchmarks/supply-chain/foundgine` (reuses the converted supply-chain sample), `benchmarks/foundgine-agent` (high-assurance
runtime, no semantic model). Spring baselines untouched.

## No Foundgine model (nothing to convert)
Run1, Run2, Run3, Temporal samples, Advanced `Agent`, `CoffeeBeanery.LoadTest`, Hot Chocolate and Spring baselines.
