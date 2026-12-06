using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Product"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ProductConfiguration
{
    /// <summary>The Product contract the running application serves. Same as <see cref="ConfigureProductV1"/>.</summary>
    public static FoundgineModelBuilder ConfigureProduct(this FoundgineModelBuilder model) => model.ConfigureProductV1();

    /// <summary>Product contract of the given version (1 or 2).</summary>
    public static FoundgineModelBuilder ConfigureProduct(this FoundgineModelBuilder model, int version) => version switch
    {
        1 => model.ConfigureProductV1(),
        2 => model.ConfigureProductV2(),
        _ => throw new ArgumentOutOfRangeException(nameof(version), version, "Supported Product contract versions are 1 and 2.")
    };

    /// <summary>Version 1 of the Product contract.</summary>
    public static FoundgineModelBuilder ConfigureProductV1(this FoundgineModelBuilder model) => model
        .ConfigureProductStructure()
        .IdentityMap<Product>(e => Overlay(e, ["Item", "Item2"], skuPattern: "^[A-Z0-9-]{3,32}$", maxSafetyStock: null));

    /// <summary>Version 2: one more alias, a wider SKU pattern and an upper bound on safety stock. Structure is shared with v1.</summary>
    public static FoundgineModelBuilder ConfigureProductV2(this FoundgineModelBuilder model) => model
        .ConfigureProductStructure()
        .IdentityMap<Product>(e => Overlay(e, ["Item", "Item2", "Goods"], skuPattern: "^[A-Z0-9-]{3,64}$", maxSafetyStock: 100_000m));

    /// <summary>Structure shared by every version of Product: dimensions, relationships and persistence.</summary>
    internal static FoundgineModelBuilder ConfigureProductStructure(this FoundgineModelBuilder model) => model
        .Semantic<Product>(s =>
        {
            s.HasDimension(x => x.Category).As("category");
            s.HasRelationship(x => x.Components).To<ProductComponent>().Named("components");
            s.HasRelationship(x => x.PurchaseOrderLines).To<PurchaseOrderLine>().Named("purchaseOrderLines");
            s.HasRelationship(x => x.UsedInComponents).To<ProductComponent>().Named("usedInComponents");
        })
        .Persistence<Product>(p =>
        {
            p.ToTable("products");
            p.HasIndex(x => x.Category);
        });

    // The hand-authored semantic overlay: application meaning (aliases, constraints, capabilities, typed
    // relationships) on top of the structure discovered from the model. Versions differ only in the arguments.
    private static SemanticEntityBuilder<Product> Overlay(
        SemanticEntityBuilder<Product> e, string[] aliases, string skuPattern, decimal? maxSafetyStock) => e
        .Aliases(aliases)
        .Identity(x => x.Id)
        .Field(x => x.Sku)
        .FieldAlias(x => x.Sku, "PartNumber")
        .Constraint(x => x.Sku, SemanticConstraint.Pattern(skuPattern))
        .Field(x => x.Name)
        .Field(x => x.Category,
            capabilities: SemanticFieldCapabilities.Filterable |
                          SemanticFieldCapabilities.Sortable |
                          SemanticFieldCapabilities.Selectable)
        .Field(x => x.SafetyStock,
            capabilities: SemanticFieldCapabilities.Default |
                          SemanticFieldCapabilities.Writable)
        .Constraint(x => x.SafetyStock, SemanticConstraint.Range(minimum: 0m, maximum: maxSafetyStock))
        .Relationship(
            "components",
            x => x.Id,
            (ProductComponent x) => x.ParentProductId,
            EntityId.Create("ProductComponent"),
            RelationshipCardinality.Many);
}
