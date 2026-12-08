# Fluent model configuration and C# / Java parity

## Purpose

`FoundgineModel` is the composition root for an application's semantic contract. The root should register configuration; it should not become a second place where every entity's rules are hand-written. Keep entity-specific meaning, persistence mapping and scope declarations in focused configuration classes. Keep reusable compilation, validation and execution behavior in Foundgine.Core and Foundgine.Runtime.

The configuration compiles to a `MetadataRegistry`, which is consumed by the runtime and providers.

## Configuration responsibilities

| Concern | C# fluent API | Java fluent API | Ownership |
|---|---|---|---|
| Model composition | `FoundgineModel` / `FoundgineModelBuilder` | `FoundgineModel` / `FoundgineModelRegistrar` | Application model root |
| Entity semantics | `FoundgineModelConfiguration<TEntity>` | `FoundgineModelConfiguration<TEntity>` | Per-entity configuration |
| Persistence | `FoundginePersistenceConfiguration<TEntity>` | `FoundginePersistenceConfiguration<TEntity>` | Per-entity storage configuration |
| Model-to-storage mapping | `FoundgineEntityMap<TModel, TEntity>` and `IdentityMap<TEntity>()` | `FoundgineEntityMap<TModel, TEntity>` and `identityMap(s)` | Mapping configuration |
| Physical relationships | `FoundgineConnectionConfiguration` | `FoundgineConnectionConfiguration` | Connection configuration |
| Model connections | `FoundgineModelConnectionConfiguration<TModel>` | `FoundgineModelConnectionConfiguration<TModel>` | Model-connection configuration |
| Authorization | `FoundgineAuthorization` fluent declarations and entity configuration | `FoundgineAuthorization` fluent declarations and configuration classes | Application policy configuration |

## C# example

The current Shop comparison sample uses a small composition root and separate entity configuration classes:

```csharp
public sealed class ShopModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model.Configure<OrderSemanticConfiguration>()
            .Configure<OrderLineSemanticConfiguration>()
            .Configure<CustomerPersistenceConfiguration>()
            .Configure<ProductPersistenceConfiguration>()
            .Configure<OrderPersistenceConfiguration>()
            .Configure<OrderLinePersistenceConfiguration>()
            .IdentityMap<Customer>()
            .IdentityMap<Product>()
            .IdentityMap<Order>()
            .IdentityMap<OrderLine>();
    }
}
```

A semantic configuration owns relationships for its entity:

```csharp
public sealed class OrderSemanticConfiguration : FoundgineModelConfiguration<Order>
{
    public override void Configure(FoundgineModelBuilder<Order> model)
    {
        model.HasRelationship(x => x.Customer).To<Customer>().WithMany(x => x.Orders);
        model.HasRelationship(x => x.Lines).To<OrderLine>();
    }
}
```

## Java example

Java uses the same configuration concepts with Java's class registration and method-reference style:

```java
public final class ShopModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        model.configure(CustomerSemantics.class);
        model.configure(OrderSemantics.class);
        model.configure(OrderLineSemantics.class);
        model.configure(ProductSemantics.class);
        model.configure(CustomerTable.class);
        model.configure(ProductTable.class);
        model.configure(OrderTable.class);
        model.configure(OrderLineTable.class);
        model.identityMaps(Customer.class, Product.class, Order.class, OrderLine.class);
        model.configure(Connections.class);
    }
}
```

An entity configuration uses `FoundgineModelConfiguration<TEntity>` and method references:

```java
final class OrderSemantics extends FoundgineModelConfiguration<Order> {
    @Override public void configure(FoundgineModelBuilder<Order> model) {
        model.toEntity("Order");
        model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        model.hasMany("lines", OrderLine.class);
    }
}
```

## Parity statement

C# and Java provide the same model-configuration responsibilities and compile the configured model into the same provider-independent metadata contract. The APIs are intentionally idiomatic rather than textually identical: C# uses generic type registration and fluent extension chaining; Java uses `Class` registration, method references and its registrar.

Parity must be stated at the capability level, not inferred from similar class names. For a parity claim, check all three:

1. Both implementations expose the same semantic/configuration contract for the capability.
2. The relevant cross-language conformance or parity tests exercise the behavior, not merely compile the declarations.
3. The corresponding C# and Java workflow jobs pass for the commit being described.

The shared conformance fixtures live in `src/conformance/`; Java and C# build/test gates are defined in `.github/workflows/java-build.yml` and `.github/workflows/csharp-build.yml`. Provider and framework-adapter parity is tracked separately in [the implementation map](implementation-map.md) and [conformance and hardening](conformance-hardening.md). Do not extend a core semantic-model parity statement to every provider, integration or operational feature.

## Advanced Supply Chain reference

The Advanced Supply Chain sample demonstrates the same separation at larger scale:

- C#: `src/csharp/samples/Foundgine.SupplyChain.Advanced/Semantic/Semantics/Configuration/` and `SupplyChainModel.cs`.
- Java: `src/java/samples/foundgine-supply-chain-advanced/.../model/` and `SupplyChainFoundgineModel.java`.

Both model roots compose entity configuration, persistence, relationships and authorization. Their source organization differs to fit each language; the contract and security intent should be compared through the corresponding tests and shared fixtures.

## Rules for contributors

- Put application/domain declarations in configuration classes, not in runtime helpers.
- Put generic reusable validation and execution behavior in Core/Runtime, not duplicated sample code.
- Keep the model root declarative: compose configuration classes and identity maps.
- Keep Java and C# examples aligned to the current samples; don't copy an old inline API into a new tutorial.
- Update website snippets, `docs/`, `docs/wiki/`, `llms.txt` and `llms-full.md` when a public configuration API changes.
