# Fluent authorization and AOT generation migration

Status: active implementation plan. For the latest applied work and verification limits, see `AUTHORIZATION-FLUENT-MIGRATION-STATUS.md`.

## Objective

Move application authorization declarations into the same fluent configuration model used for semantic entities, relationships, and persistence. Generate the repetitive host-facing authorization artifacts at build time for both C# and Java. Keep protocol adapters, identity-provider validation, and application-specific business workflows as explicit extension points.

The target is not a single monolithic configuration class. Base declarations and overlays remain separate configuration classes; overlays may add declarations, narrow/override policy, or provide host-specific integration.

## Important boundary

Foundgine should own the provider-independent authorization contract:

- roles and capability grants;
- entity read/write permissions;
- row predicates;
- field and relationship permissions;
- claim-to-actor mapping and trusted execution-context projection;
- query-root role mappings derived from entity permissions;
- generated policy and registration code.

The host or identity integration still owns credential validation and trust establishment (signature, issuer, audience, expiry, key rotation, and authentication scheme). A source generator must never turn an unvalidated request value into an authorization claim. JWT parsing in a comparison baseline is not a Foundgine semantic-policy declaration and must not be removed merely to make the Foundgine side look smaller.

## Repository findings

### C#

| Area | Current implementation | Migration direction |
|---|---|---|
| Comparison Shop benchmark | `src/csharp/benchmarks/Comparison.Performance/Foundgine.Shop/Auth.cs` contains `ShopAuthorizationPolicy`; `Program.cs` separately declares role grants and a `ShopContext()` claim projection. | Replace policy, grants, root-role map, and context projection with generated artifacts from the Shop model's fluent authorization declaration. Keep ASP.NET JWT bearer validation explicit. |
| Comparison Shop sample | `src/csharp/samples/Foundgine.Comparison/Foundgine.Shop/Auth.cs` and `Program.cs` mirror the benchmark implementation. | Migrate in lockstep with the benchmark so sample and benchmark do not drift. |
| SupplyChain benchmark | `src/csharp/benchmarks/SupplyChain.Performance/Foundgine.SupplyChain.BenchmarkApi/WarrantSemanticAuthorizationPolicy.cs`; `Program.cs` creates the policy and context values. | Move role/entity/row policy declarations into a shared fluent authorization overlay; preserve warrant verification and provider-specific setup. |
| SupplyChain sample | `src/csharp/samples/Foundgine.SupplyChain/Application/Authorization.cs`. | Convert declaration to a fluent overlay and generate the repetitive policy/registration. |
| SupplyChain Advanced | `src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Authorization/SupplyChainAuthorization.cs`. | Convert declarations without weakening sensitive-field, relationship, row, or MCP penetration behavior. Keep tests as regression contracts. |
| AgentEndToEnd layered fixture | `src/csharp/benchmarks/AgentEndToEnd/Fixtures/SupplyChain.Layered/Application/Authorization.cs`; the earlier audit also found attribute-based model metadata in this fixture. | Convert the model and authorization declarations to fluent configuration. Keep this fixture's high-assurance execution/ledger components; those are not authorization boilerplate. |
| SupplyChain Advanced benchmark MCP host | `src/csharp/samples/Foundgine.SupplyChain.Advanced.Benchmark/MCP.Foundgine/Program.cs` (if present in a later repository revision). | Replace `AllowAllSemanticAuthorizationPolicy` only where the sample's actual authorization contract requires it; never substitute allow-all for a configured policy. |

### Java

| Area | Current implementation | Migration direction |
|---|---|---|
| Comparison Shop | `src/java/samples/foundgine-comparison/foundgine-shop/.../ShopAuth.java`, `ShopPolicy.java`, and `ShopGraphQL.java`. | Derive grants, root-role mappings, row policy, and trusted context projection from fluent model configuration. Keep the JDK JWT authenticator explicit as a benchmark-specific authentication adapter. |
| SupplyChain | `src/java/samples/foundgine-supply-chain/.../Authorization.java` and `.../jpa/SupplyChainPolicy.java`. | Move declarations into a fluent authorization overlay and generate the repetitive policy adapter. |
| SupplyChain Advanced | `src/java/samples/foundgine-supply-chain-advanced/.../authorization/Authorization.java`, `SupplyChainAuthorization.java`, and `.../jpa/AdvancedJpaPolicy.java`. | Preserve all field/relationship/row and mutation restrictions while generating adapters. |
| Java benchmarks | Most Java benchmark modules reuse sample models; the high-assurance Agent benchmark authorization stores and execution bindings are separate infrastructure. | Reuse the generated model/policy artifacts; do not delete persistence, warrant, or execution-authority components. |

## Existing API and generator gap

- C# `FoundgineModelBuilder` already supports semantic, persistence, mapping, connection, and configuration-class composition. `FoundgineModelConnectionBuilder.Authorize(...)` lowers a constrained expression tree to `AuthorizationPredicate`, but it is connection-scoped and does not provide a role/claim/entity authorization model.
- Java `FoundgineModelConnectionEntityBuilder.authorize(...)` provides a similar connection-scoped predicate builder. The central `FoundgineModelRegistrar` is the natural place to register independent authorization overlays.
- C# `Foundgine.Providers.Aot.Generator` and the Java `foundgine-aot-generator` processor inspect a documented subset of fluent authorization declarations. Unsupported expression shapes must fail generation rather than silently dropping restrictions.
- Java fluent authorization generation emits typed `AuthorizationDeclarationIr` source and a `createAuthorizationModel(...)` factory. The processor copy packaged in `foundgine-providers` is maintained in lockstep with the `foundgine-aot-generator` module.

## Required fluent contract

The API should express the following without application-authored policy classes:

1. **Identity mapping** — explicitly map trusted subject, tenant, role(s), and actor claims. Claim parsing must be typed and fail closed. Values must be sourced only from the authenticated principal/security context.
2. **Roles and capabilities** — declare role names and named capabilities, then grant capabilities to roles.
3. **Entity permissions** — declare read and write access per entity, including whether access is a query root or nested-only.
4. **Row predicates** — declare provider-independent predicates against actor claims and entity members. Only a documented expression subset should be accepted and validated at build time.
5. **Field permissions** — independently allow/deny read and write access to fields. A field referenced only in a filter, order, aggregate, or nested predicate must be authorized too; selection-only checks are insufficient.
6. **Relationship permissions** — independently allow/deny relationship traversal and writes.
7. **Overlays** — named configuration classes with explicit additive, narrowing, and override semantics. Conflicting declarations must fail with diagnostics unless an explicit override operation is used.
8. **Generated integrations** — generate a policy adapter, trusted execution-context projection, role capability grants, GraphQL query-root role map, REST guards, MCP registration/guards, and validation/registration code from the same compiled authorization model.

## AOT generation contract

The implementation must distinguish three layers:

- **Fluent declaration:** user-authored configuration classes and typed expressions.
- **Validated intermediate representation:** deterministic, provider-independent authorization IR; no expression-tree compilation, reflection-driven policy discovery, or runtime code generation.
- **Generated adapters:** C# source-generator output and Java annotation-processor output that consume the IR and implement the existing host interfaces.

The generator must report compile-time diagnostics for unsupported expressions, missing claim bindings, unknown entities/members, duplicate grants, invalid overrides, and invalid root/nested declarations. Generated output must be deterministic and inspectable. Runtime fallback must be explicit and must not be described as AOT generation.

## Security and parity acceptance criteria

- Missing, malformed, or wrongly typed claims deny access; they never broaden it.
- Multiple roles combine according to documented least-privilege semantics. An unrestricted grant must not accidentally erase a restrictive row predicate from another role unless that override is explicitly declared.
- Entity, field, relationship, write, and named-operation decisions remain independent.
- Filter/order/aggregate/relationship path members are authorized, including nested `AND`/`OR`/`ALL`/`SOME`/`NONE` predicates, to prevent row-count and ordering side channels.
- Row predicates are preserved into provider execution; they are not evaluated client-side or dropped during plan compilation.
- GraphQL, REST, MCP, and direct SDK execution use the same compiled authorization model.
- Generated code contains no reflection-based member lookup, `Expression.Compile`, dynamic assembly, or runtime source generation.
- C# and Java produce equivalent authorization decisions for shared parity vectors.
- Existing penetration tests remain and new tests cover filter-only fields, order-only fields, aggregate paths, nested relationships, multiple roles, missing claims, malformed claims, overlay conflicts, and generated-code parity.
- Manual comparison implementations remain intact on the baseline side. Only Foundgine-side declarations/adapters are migrated.

## Environment verification note

The uploaded archive was extracted and inspected successfully. The execution environment used for this checkpoint does not have `dotnet` or `mvn` on `PATH`, so a build/test result cannot be claimed here. Static source inspection is not a substitute for the repository's CI build matrix.

## Recommended implementation order

1. Define and test the shared authorization IR and overlay semantics in Core (C# and Java).
2. Add typed fluent builders for identity, roles, entities, row rules, fields, relationships, and writes.
3. Add C# source-generator and Java annotation-processor support for the fluent declaration contract; add compile-time diagnostics and generated-code snapshots.
4. Migrate Comparison Shop first, keeping the baseline untouched and comparing generated behavior against the existing policy test vectors.
5. Migrate SupplyChain, SupplyChain Advanced, and AgentEndToEnd fixtures.
6. Migrate all remaining sample and benchmark consumers; remove obsolete manual adapters only after parity tests pass.
7. Run full C# and Java build/test suites, generated-code inspection, and security penetration suites before cutting a release.

## Checkpoint 2 implementation status

The following C# foundation is now present in the working tree:

- `FoundgineModelBuilder.Authorization<TActor>(...)` declares typed actor-claim bindings and role/entity read rules.
- `FoundgineRoleAuthorizationBuilder<TActor>` supports unrestricted reads, conditional row reads, and nested-only read declarations.
- `FoundgineAuthorizationModel` (Java: `com.foundgine.runtime.authorization`, in `foundgine-runtime`) validates declarations against configured semantic model types, projects only authenticated-principal claims into `ExecutionContext`, exposes GraphQL root-role mappings, and creates an `ISemanticAuthorizationPolicy` adapter.
- Multiple active role predicates are composed with AND (least privilege); an unrestricted role grant does not erase a restrictive predicate from another active role.
- Missing or malformed typed claims retain a fail-closed row predicate and are surfaced through `MissingClaimError`.
- The C# Comparison Shop sample and benchmark now declare the row rules in `ShopModel`; their handwritten `ShopAuthorizationPolicy` was removed. The JWT-to-warrant authentication bridge remains explicit. GraphQL root-role values and missing-claim checks are now derived from the same authorization declaration.
- C# tests were added for claim projection, root-role derivation, conditional policies, malformed claims, and multi-role composition.
- Java now has the corresponding `FoundgineModelRegistrar.authorization(...)` API, typed method-reference claim bindings, equality row predicates, nested-only declarations, additive same-actor overlays, explicit override methods, trusted `AuthorizationIdentity` projection, root-role derivation, and a policy adapter.
- The Java Comparison Shop sample now declares customer/manager rules in `ShopModel`; `ShopPolicy.java` was removed. `ShopAuth.mapGrants` and `ShopGraphQL` derive grants/root roles and missing-claim checks from the same authorization model. JWT validation remains in the authentication adapter. Java's first `readWhere` overload intentionally supports typed member equality; it does not yet have the broader boolean expression DSL available in C#.
- Java tests were added for typed claim projection, root-role derivation, conditional policies, malformed claims, and broad-role non-widening.

This is an initial runtime/IR foundation, **not yet the requested AOT generator**. The current source generator still discovers attribute declarations and does not yet emit authorization adapters from fluent declarations. Java has not yet been migrated. REST/MCP root enforcement, field and relationship grants, write capabilities, named capabilities, and overlay override semantics were still outstanding at that initial foundation snapshot; subsequent work is recorded in the continuation sections below. No release or build verification is claimed in this checkpoint.


## Checkpoint 2 continuation — Java field-selection parity

The Java authorization runtime and AOT path now carry scalar field selections:

- `FoundgineFieldSelectionBuilder` supports the same default-allow, `exclude`, `excludeAll`, `include`, and `includeAll` reset semantics as the C# builder. A selection does not grant entity read access by itself.
- Active role grants intersect their field permissions, so a broader role cannot re-expose a field excluded by another active role. The selection applies to both field reads and writes.
- `FoundgineAuthorizationModel.fromGeneratedDeclaration(...)` validates selected member names against the supplied entity types, rejects unknown members, and rejects relationship-valued members using relationship annotations, collection types, and known generated entity types.
- The Java processor extracts direct method-reference selection chains. It emits IR schema version 2 only when a field selection is present; schema version 3 remains the combined schema when capability conditions are present. Block lambdas, indirect chains, unsupported operations, and invalid `include(...)` ordering are compile-time errors.
- The processor source in `foundgine-providers` is intentionally retained because that artifact packages the annotation processor. It is synchronized with `foundgine-aot-generator`; both modules have matching processor parity tests.

Tests added cover defaults, exclusions, allow-lists declared before reads, `includeAll` reset, invalid `include`, selection-only non-grants, multi-role non-widening, writes, semantic/PascalCase and declared/camelCase field IDs, typoed and relationship members, generated-declaration enforcement, schema-version selection, and unsupported-selection diagnostics.

**Verification status:** not build-verified in this environment; Maven is not installed. Run the Java reactor tests before treating CP2 as complete.
