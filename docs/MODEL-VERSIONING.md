# Semantic model versioning

Foundgine keeps the human-facing model label separate from the semantic contract fingerprint.

- A **label** (`v1`, `v2`, `2026-12`) is selected by an application and is useful for routing and rollout.
- The **contract fingerprint** is computed from canonical semantic declarations. `SemanticVersionSet` carries it as `sha256:<fingerprint>` and it remains the integrity identity used by approvals and execution evidence.

Changing a model while keeping its label is allowed during development. The new contract receives a new fingerprint, so an approval for the old contract cannot be reused merely because the label is unchanged.

## C#

```csharp
services.AddFoundgine(options => options
    .AddModel("v1", new ErpModelV1().Build())
    .AddModel("v2", new ErpModelV2().Build(), isDefault: true)
    .ConfigureAuthorization(/* host authorization */));

var catalog = serviceProvider.GetRequiredService<IFoundgineModelCatalog>();
var selected = catalog.Get("v1");
var current = catalog.GetDefault();
```

The configured model catalog is registered as `IFoundgineModelCatalog`. A single registered model is implicitly the default; when multiple models are registered, exactly one must be marked `isDefault: true`.

## Java

```java
var options = new FoundgineOptions()
    .addModel("v1", ErpModelV1.build(), false)
    .addModel("v2", ErpModelV2.build(), true)
    .authorizationPolicy(policy);

FoundgineServiceCollectionExtensions.addFoundgine(registry, options, compiler, provider);
var catalog = registry.getRequiredService(IFoundgineModelCatalog.class);
var selected = catalog.get("v1");
var current = catalog.getDefault();
```

Java uses the same label validation, duplicate detection, explicit-default rule, immutable registration, and content-derived version set.

## Runtime boundary

The catalog resolves a model registration, not an already-running engine. The current hosting API creates one engine from the default model during `AddFoundgine`/`addFoundgine`. Applications that need simultaneous execution against multiple model versions must compose a separately scoped engine/provider registration for each selected model; request-driven engine switching is intentionally not inferred from a caller-supplied label.


## Version-scoped authorization

Each named registration may carry its own `ISemanticAuthorizationPolicy`. The selected versioned runtime uses that policy when constructing its engine; it does not fall back to another version's policy. The host-level policy remains the fallback for registrations that intentionally omit a version override.

C#:

```csharp
services.AddFoundgine(options => options
    .AddModel("v1", modelV1, authorizationV1)
    .AddModel("v2", modelV2, authorizationV2, isDefault: true));
```

Java:

```java
var options = new FoundgineOptions()
    .addModel("v1", modelV1, authorizationV1, false)
    .addModel("v2", modelV2, authorizationV2, true);
```

A policy override for an unknown label is rejected during catalog construction. Policies are immutable references from the registration's perspective; applications should provide thread-safe policy implementations and should not mutate a policy after startup. Version-specific mutation schemas and providers are a separate capability and are not implied by this authorization feature.

## Version-scoped mutation schemas and providers

A model release can now own its mutation schema and batch execution provider. Configure the pair against an already registered label; partial pairs, duplicate configuration, and unknown labels are rejected. When any release has version-scoped mutation configuration, hosting exposes `IFoundgineVersionedMutationCatalog` and does not register the legacy host-wide `IFoundgineMutations` singleton as a fallback.

C#:

```csharp
services.AddFoundgine(options => options
    .AddModel("v1", modelV1, authorizationV1)
    .ConfigureModelMutations("v1", schemaV1, providerV1)
    .AddModel("v2", modelV2, authorizationV2, isDefault: true)
    .ConfigureModelMutations("v2", schemaV2, providerV2));

using var mutationLease = serviceProvider
    .GetRequiredService<IFoundgineVersionedMutationCatalog>()
    .Acquire("v2");
var mutations = mutationLease.Engine;
```

Java:

```java
var options = new FoundgineOptions()
    .addModel("v1", modelV1, authorizationV1, false)
    .configureModelMutations("v1", schemaV1, providerV1)
    .addModel("v2", modelV2, authorizationV2, true)
    .configureModelMutations("v2", schemaV2, providerV2);

try (var mutationLease = registry
        .getRequiredService(IFoundgineVersionedMutationCatalog.class)
        .acquire("v2")) {
    var mutations = mutationLease.engine();
    // Execute the full mutation operation while the lease remains open.
}
```

Mutation acquisition first passes through the versioned runtime catalog's lifecycle admission gate. A release in `Retiring` or `Retired` state cannot obtain a mutation engine. `Acquire` returns a lease that must remain open through provider execution and ledger finalization; retirement refuses completion while such leases remain active. The selected registration must supply its own schema, provider, and authorization policy; mutation resolution deliberately does not borrow those dependencies from the host default. Mutation engines are cached by model label.

Mutation plan fingerprints now include the model release label and contract fingerprint. For version-labelled models, idempotency ledger keys are namespaced by the release label and contract fingerprint before ledger access, so the same caller-provided key in different releases or changed contracts cannot replay or block another contract. Unlabelled, single-model deployments retain their existing idempotency-key representation.

The versioned mutation catalog currently resolves provider instances registered in the model configuration. A per-version provider factory for fresh scoped resources remains outstanding; applications needing per-batch scopes must currently provide an adapter that manages its own scope. Approval persistence and ledger storage may still be physically shared, but approval plan fingerprints and idempotency keys are release-bound.
