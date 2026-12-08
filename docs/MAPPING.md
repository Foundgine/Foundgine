# Mapping and Connections

> This page covers relationship **connections**. Mapping domain types to tables and columns, and generated mapping metadata, is described in [Domain / persistence mapping](DOMAIN-PERSISTENCE-MAPPING.md).

Foundgine does not populate domain models or EF entities.

EF remains the authority for the relational entity model: keys, columns and
relationships. Foundgine records the semantic connections that an application
can visit and compiles the useful correspondence information ahead of time.

## Default convention

A connection automatically uses ordinary member-name and type convention:

```text
Product.Id -> Contract.Id
```

No mapping code is required when the source and target members have the same
name and compatible type.

## Plain LINQ for exceptions

When convention is not enough, the connection can be described with an
ordinary LINQ expression that projects **values**, not an entity or model:

```csharp
[FoundgineConnection(typeof(Contract), Name = "Contract")]
public static Expression<Func<Product, object>> ContractProjection =>
    product => new
    {
        product.Id,
        ContractType = ProductConversions.ToContractType(product.ProductType)
    };
```

The anonymous projection is only a compile-time description. Foundgine never
executes it and never constructs a `Contract`.

The target member name comes from the anonymous projection member:

```csharp
ContractType = ...
```

An unrenamed member keeps the source member name:

```csharp
product.Id
```

This gives us plain C# for the exceptional cases without creating a mapping
DSL.

## Conversions

Conversions remain ordinary application code:

```csharp
[FoundgineConversion(typeof(ProductType), typeof(ContractType))]
public static ContractType ToContractType(ProductType value) => value switch
{
    ProductType.CreditCard => ContractType.CreditCard,
    ProductType.Mortgage => ContractType.Mortgage,
    ProductType.PersonalLoan => ContractType.PersonalLoan,
    _ => throw new ArgumentOutOfRangeException(nameof(value))
};
```

The AOT generator records the conversion identity. It does not invoke the
method while generating metadata.

## Fluent configuration

Attributes (or Java annotations) are not the only way to describe the model. The fluent API builds the same provider-independent `MetadataRegistry` from plain classes. Use a small `FoundgineModel` composition root and focused configuration classes; do not put all entity declarations into one growing model class.

| Concern | C# | Java |
|---|---|---|
| Model root | `FoundgineModel` / `FoundgineModelBuilder` | `FoundgineModel` / `FoundgineModelRegistrar` |
| Semantic entity, aliases, dimensions, relationships | `FoundgineModelConfiguration<TEntity>` | `FoundgineModelConfiguration<TEntity>` |
| Table, columns, key, indexes | `FoundginePersistenceConfiguration<TEntity>` | `FoundginePersistenceConfiguration<TEntity>` |
| Model-to-storage mapping | `FoundgineEntityMap<TModel, TEntity>`; `IdentityMap<TEntity>()` | `FoundgineEntityMap<TModel, TEntity>`; `identityMap(s)` |
| Physical relationship / foreign key | `FoundgineConnectionConfiguration` | `FoundgineConnectionConfiguration` |
| Model connection | `FoundgineModelConnectionConfiguration<TModel>` | `FoundgineModelConnectionConfiguration<TModel>` |

C# registers generic configuration types and supports fluent composition:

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

Java uses the registrar and class literals:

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

These are language-idiomatic surfaces over the same configuration responsibilities, not textually identical APIs. The canonical examples are the C# and Java Foundgine Shop comparison samples. The [fluent configuration wiki](wiki/fluent-configuration.md) records the parity boundary and links the Advanced Supply Chain reference implementation.

`Build()` / `build()` validates the composed set and returns a `MetadataRegistry`. Identity maps avoid a handwritten member map when model and storage types are the same. Use explicit entity maps and connection configuration when names, types or physical foreign keys differ. Configuration order does not replace relationship validation.

### Relationships and foreign keys

```csharp
connections.HasRelationship<Customer, SalesOrder>()
    .Using<CustomerERP, SalesOrderERP>()
    .HasForeignKey(o => o.CustomerId)      // key on the target storage type (1 - *)
    .References(c => c.Id);
```

One connection configures both directions of a pair. Use `HasForeignKeyOnSource`
(`hasForeignKeyOnSource`) when the source owns the key (* - 1).

The connection can often be left out: a relationship with no connection gets
its foreign key from member names (`Shipment.Order` -> `Shipment.OrderId`, the
collection `Customer.Orders` -> `SalesOrder.CustomerId`), pointing at the target's
`Id`. Likewise a mapped `Id` is the primary key without `HasKey`, and an entity map
alone defines an entity named after the model type. In Java the member names are
lowerCamelCase (`shipment.order` -> `orderId`, key `id`), taken from the getter or
record component. Write the explicit form when the
names differ or the same two models are related more than once. See the Core
configuration README.

### Conversions and authorization on connections

```csharp
connections.HasConnection<CustomerERP>(x => x.Customer)
    .Maps(x => x.CustomerId, e => e.Id)
    .Maps(x => x.CustomerCode, e => e.CodeNumber, int.Parse)   // conversion
    .Authorize<UserContext>("CanVisit",
        (user, customer) => user.TenantId == customer.TenantId);
```

`Maps(source, target)` needs identical types; the three-argument form records a
`ConversionMetadata` for the type pair. Foundgine never calls the delegate. The
authorization lambda is read as an expression tree and supports member access on
the two parameters, constants, `==`, `!=`, `&&`, `||` and `!`; anything else is
reported by `Build()`. The Java equivalent uses a small operand builder:
`.authorize(Ctx.class, "SameTenant", a -> a.context(Ctx::tenantId).eq(a.resource(Supplier::tenantId)))`.

### Limits

- Composite primary keys and composite foreign keys are not supported.
- Conversions exist on model connections only; entity maps require identical types.
- Connection fields are not inferred by name; list each `Maps(...)`.
- `FoundgineModel` subclasses are not discovered by the source generator, so
  `Build()` runs at startup.

## Connection semantics

A connection is a visitable semantic edge:

```text
Product
  |
  +-- Contract
        |
        +-- Id           <- Product.Id
        +-- ContractType <- Product.ProductType
                             via ToContractType
```

The relationship used to communicate with the target remains storage/EF
metadata. Foundgine's connection metadata describes the semantic visit and the
field correspondences needed by the planner.

## Design rule

Keep this boundary strict:

```text
EF entities        -> storage truth
Domain models      -> application truth
Connections        -> semantic topology
LINQ projection    -> exceptional correspondence
AOT                -> compile-time resolution
Plans              -> requested traversal
Provider           -> execution
```

No object mapper belongs in the foundation.

## AOT connection traversal

Once a connection is resolved, it is preserved as a distinct edge in the
provider-independent semantic graph:

```text
Root
 |
 +-- relationship --> Entity
 |
 +-- connection  --> Entity
```

The planner does not rediscover the connection. It emits
`ExecutionOperation.TraverseConnection` and carries the `ConnectionId` forward
into the execution plan.

That distinction is intentional:

- a relationship is the relational/EF edge;
- a connection is the application's semantic communication edge;
- the execution plan records which kind of edge the request traversed.

The provider can therefore decide how to execute the traversal without the
semantic layer learning SQL, joins, or ORM mechanics.

## Authorization expressions

Authorization for a semantic connection can be declared as an ordinary LINQ expression:

```csharp
[FoundgineAuthorization(10, Name = "CanVisitContract")]
public static Expression<Func<UserContext, Contract, bool>> CanVisitContract =>
    (user, contract) => user.TenantId == contract.TenantId;
```

The expression is a compile-time declaration. Foundgine records its source and
strongly typed context/resource identities in `AuthorizationMetadata`; it does
not instantiate or populate either object. Provider-specific lowering of the
predicate belongs to the planning/provider layer.

---

Next: [Open Intent API](OPEN-INTENT-API.md)

