# Fluent authorization compiler front ends

## Purpose

C# and Java Shop authorization is extracted from a dedicated authorization-only `FoundgineModel` declaration. The Shop metadata models no longer execute the authorization builder at startup. The fluent declarations remain the source of truth.

## Current supported subset

The initial front ends recognize:

- `Authorization<TActor>(...)` / `authorization(Actor.class)`;
- direct actor claim bindings to constant claim names;
- named roles;
- entity-wide read grants;
- nested-only read grants;
- direct actor-member equality predicates against direct resource members;
- explicit `OverrideRead`, `OverrideReadNested`, and `OverrideReadWhere` declarations (C# uses the `OverrideRead` overload with or without a predicate).

Within one role, a repeated entity declaration is now a compile-time error unless it uses an explicit override method. Overrides replace the prior grant for that entity in source order. The Java and C# front ends emit the same final entity-grant semantics for this supported read subset.

The generated artifact is a deterministic, versioned JSON declaration (`SchemaVersion`/`SCHEMA_VERSION`, plus `Json`/`JSON`) and an executable factory (`CreateAuthorizationModel` / `createAuthorizationModel`). Entity, role, and grant ordering is canonicalized. C# emits diagnostics for unsupported predicate syntax and unsupported write/field/relationship/capability/overlay declaration families instead of silently dropping them. Java reports compiler errors for malformed conditional reads, duplicate declarations without explicit overrides, and the currently unsupported write/field/relationship/capability/overlay declaration families.

The C# comparison Shop sample and benchmark, and the Java comparison Shop sample, consume the generated factory. Its metadata model is built separately, and its authorization model is constructed from the generated declaration. The generated factory validates the IR and binds semantic IDs to explicitly supplied application types. The existing provider-independent `FoundgineAuthorizationModel` and `ISemanticAuthorizationPolicy` contract remain the runtime boundary used by protocols.

## Deliberate limitations

The factory currently embeds canonical IR JSON and parses it at startup before constructing the authorization model. It no longer executes fluent authorization declarations or compiles their expression trees/method references at startup, but JSON parsing remains. The next AOT refinement should emit typed IR construction directly.

The current extracted subset remains read-focused: claim bindings, named roles, root/nested entity grants, direct equality predicates, and explicit per-entity read overrides. Field, relationship, write, named-capability, and role-overlay declarations are not yet extracted from fluent source. The IR/runtime now has an overlay resolution stage (add/override/narrow) when overlays are supplied in the declaration, but the current front ends still emit an empty overlay list. Complex predicates and semantic-symbol-based compile-time validation are also outstanding. Protocol adapters still use their existing mappings and have not yet been regenerated from the authorization IR.

The C# front end currently supports record-primary-constructor actor claim type inference for the generated scalar type. The Java front end supports nested or package-level actor types and direct method-reference member names. Both front ends still need a common semantic-symbol contract before broader migration.

## Checkpoint 10 — explicit read override extraction

Both front ends now recognize explicit read replacement operations. A later override replaces the earlier grant for the same role/entity pair; an accidental duplicate is rejected. The Java processor fixture exercises a conditional read replaced by nested-only access and separately verifies duplicate rejection. A C# generator test covers the equivalent override behavior. Full build execution remains dependent on the .NET SDK and Maven dependencies.

## Next stage

1. Add matching fluent declarations for create/update/delete, field, relationship, and named-capability grants, then extract them in both front ends.
2. Add fluent overlay declarations and extract add/override/narrow operations with provenance.
3. Add semantic-symbol/type validation and a shared cross-language fixture corpus.
4. Generate protocol authorization adapters from the same IR.
5. Migrate the remaining samples and benchmarks only after Shop's generated/runtime parity is verified on full builds.
