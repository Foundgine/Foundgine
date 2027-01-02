using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ProductComponent"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class ProductComponentConfiguration
{
    public static FoundgineModelBuilder ConfigureProductComponent(this FoundgineModelBuilder model) => model
        .Persistence<ProductComponent>(p =>
        {
            p.ToTable("product_components");
            p.HasKey(x => x.ParentProductId);
            p.HasIndex(x => x.ComponentProductId);
        })
        .IdentityMap<ProductComponent>();
}
