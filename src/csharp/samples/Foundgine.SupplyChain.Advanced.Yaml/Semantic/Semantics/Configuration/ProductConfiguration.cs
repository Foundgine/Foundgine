using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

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
        .ConfigureProductContract();

    /// <summary>Version 2: a wider SKU pattern and an upper bound on safety stock; entity aliases are selected by YAML.</summary>
    public static FoundgineModelBuilder ConfigureProductV2(this FoundgineModelBuilder model) => model
        .ConfigureProductContract();

    // Semantic fields, aliases, constraints, capabilities, dimensions and relationships are owned by product.v1/v2.yaml.
    // Persistence and application-level traversals remain host configuration because they are not semantic field metadata.
    private static FoundgineModelBuilder ConfigureProductContract(this FoundgineModelBuilder model) => model
        .Persistence<Product>(p =>
        {
            p.ToTable("products");
            p.HasIndex(x => x.Category);
        })
        .IdentityMap<Product>()
        .Traversal("Product", "shipments", "purchaseOrderLines", "purchaseOrder", "shipments")
        .Traversal("Product", "supplierIncidents", "purchaseOrderLines", "purchaseOrder", "supplier", "incidents");

}
