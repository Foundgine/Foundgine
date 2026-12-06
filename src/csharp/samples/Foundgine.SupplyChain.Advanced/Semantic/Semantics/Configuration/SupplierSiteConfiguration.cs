using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="SupplierSite"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class SupplierSiteConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplierSite(this FoundgineModelBuilder model) => model
        .Semantic<SupplierSite>(s => s.HasDimension(x => x.Country).As("country"))
        .Persistence<SupplierSite>(p =>
        {
            p.ToTable("supplier_sites");
            p.HasIndex(x => x.SupplierId);
        })
        .Configure<FoundgineIdentityEntityMap<SupplierSite>>();
}
