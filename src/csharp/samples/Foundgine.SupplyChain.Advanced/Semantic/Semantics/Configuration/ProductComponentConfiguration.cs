using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ProductComponent"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class ProductComponentConfiguration
{
    public static FoundgineModelBuilder ConfigureProductComponent(this FoundgineModelBuilder model) => model
        .Semantic<ProductComponent>(s =>
        {
            s.Property(x => x.QuantityPerParent)
                .HasCapabilities(SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable)
                .HasConstraint(SemanticConstraint.Range(minimum: 0m));
            s.HasRelationship(x => x.ComponentProduct).To<Product>().Named("componentProduct").WithMany(x => x.UsedInComponents);
        })
        .Persistence<ProductComponent>(p =>
        {
            p.ToTable("product_components");
            p.HasKey(x => x.ParentProductId);
            p.HasIndex(x => x.ComponentProductId);
        })
        .IdentityMap<ProductComponent>();
}
