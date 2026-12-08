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
            // Naming the inverse lets the "UsedInComponents" connection resolve this single-valued side.
            s.HasRelationship(x => x.ComponentProduct).To<Product>().WithMany(x => x.UsedInComponents).Named("componentProduct");
            s.Property(x => x.QuantityPerParent)
                .HasCapabilities(SemanticFieldCapabilities.Default | SemanticFieldCapabilities.Writable)
                .HasConstraint(SemanticConstraint.Range(minimum: 0m));
        })
        .Persistence<ProductComponent>(p =>
        {
            p.ToTable("product_components");
            p.HasKey(x => x.ParentProductId);
            p.HasIndex(x => x.ComponentProductId);
        })
        .IdentityMap<ProductComponent>();
}
