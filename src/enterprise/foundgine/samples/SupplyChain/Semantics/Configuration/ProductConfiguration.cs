using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Product"/>: semantic meaning, persistence and the model-to-storage map.</summary>
public static partial class ProductConfiguration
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
        .ConfigureProductContract(["Item", "Item2"], skuPattern: "^[A-Z0-9-]{3,32}$", maxSafetyStock: null);

    /// <summary>Version 2: one more alias, a wider SKU pattern and an upper bound on safety stock.</summary>
    public static FoundgineModelBuilder ConfigureProductV2(this FoundgineModelBuilder model) => model
        .ConfigureProductContract(["Item", "Item2", "Goods"], skuPattern: "^[A-Z0-9-]{3,64}$", maxSafetyStock: 100_000m);

    // One ordinary semantic configuration; the versions differ only in the arguments.
    private static FoundgineModelBuilder ConfigureProductContract(
        this FoundgineModelBuilder model, string[] aliases, string skuPattern, decimal? maxSafetyStock) => model
        .Semantic<Product>(s =>
        {
            foreach (var alias in aliases) s.HasAlias(alias);
            s.Property(x => x.Sku)
                .IsRequired()
                .HasAlias("PartNumber")
                .HasConstraint(SemanticConstraint.Pattern(skuPattern));
            s.Property(x => x.Name).IsRequired();
            s.HasDimension(x => x.Category).As("category");
            s.Property(x => x.Category).IsRequired().HasCapabilities(
                SemanticFieldCapabilities.Filterable |
                SemanticFieldCapabilities.Sortable |
                SemanticFieldCapabilities.Selectable);
            s.Property(x => x.SafetyStock)
                .HasCapabilities(SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable)
                .HasConstraint(SemanticConstraint.Range(minimum: 0m, maximum: maxSafetyStock));
            s.HasRelationship(x => x.Components).To<ProductComponent>().Named("components");
            s.HasRelationship(x => x.PurchaseOrderLines).To<PurchaseOrderLine>().Named("purchaseOrderLines");
            s.HasRelationship(x => x.UsedInComponents).To<ProductComponent>().Named("usedInComponents");
        })
        .Persistence<Product>(p =>
        {
            p.ToTable("products");
            p.HasIndex(x => x.Category);
        })
        .IdentityMap<Product>()
        // Application-level traversals that structure alone cannot infer.
        .Traversal("Product", "shipments", "purchaseOrderLines", "purchaseOrder", "shipments")
        .Traversal("Product", "supplierIncidents", "purchaseOrderLines", "purchaseOrder", "supplier", "incidents");
}
