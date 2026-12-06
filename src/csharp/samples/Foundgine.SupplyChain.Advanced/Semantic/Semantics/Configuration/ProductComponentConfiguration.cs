using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ProductComponent"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ProductComponentConfiguration
{
    public static FoundgineModelBuilder ConfigureProductComponent(this FoundgineModelBuilder model) => model
        .Semantic<ProductComponent>(s => s.HasRelationship(x => x.ComponentProduct).To<Product>().Named("componentProduct").WithMany(x => x.UsedInComponents))
        .Persistence<ProductComponent>(p =>
        {
            p.ToTable("product_components");
            p.HasKey(x => x.ParentProductId);
            p.HasIndex(x => x.ComponentProductId);
        })
        .Configure<FoundgineIdentityEntityMap<ProductComponent>>();
}
