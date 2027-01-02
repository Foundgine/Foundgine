using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Supplier"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class SupplierConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplier(this FoundgineModelBuilder model) => model
        .Persistence<Supplier>(p =>
        {
            p.ToTable("suppliers");
            p.Property(x => x.Name).HasMaxLength(200).IsRequired();
            p.HasIndex(x => x.Country);
        })
        .IdentityMap<Supplier>();
}
