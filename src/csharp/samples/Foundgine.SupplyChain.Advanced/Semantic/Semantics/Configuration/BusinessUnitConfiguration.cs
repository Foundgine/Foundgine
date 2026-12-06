using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="BusinessUnit"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class BusinessUnitConfiguration
{
    public static FoundgineModelBuilder ConfigureBusinessUnit(this FoundgineModelBuilder model) => model
        .Semantic<BusinessUnit>(s => s.HasDimension(x => x.CompanyId).As("company"))
        .Persistence<BusinessUnit>(p =>
        {
            p.ToTable("business_units");
            p.HasIndex(x => x.CompanyId);
        })
        .Configure<FoundgineIdentityEntityMap<BusinessUnit>>();
}
