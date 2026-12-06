using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Product"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ProductConfiguration
{
    public static FoundgineModelBuilder ConfigureProduct(this FoundgineModelBuilder model) => model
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
        })
        .Configure<FoundgineIdentityEntityMap<Product>>();
}
