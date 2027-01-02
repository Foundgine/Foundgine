using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="SupplierSite"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class SupplierSiteConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplierSite(this FoundgineModelBuilder model) => model
        .Persistence<SupplierSite>(p =>
        {
            p.ToTable("supplier_sites");
            p.HasIndex(x => x.SupplierId);
        })
        .IdentityMap<SupplierSite>();
}
