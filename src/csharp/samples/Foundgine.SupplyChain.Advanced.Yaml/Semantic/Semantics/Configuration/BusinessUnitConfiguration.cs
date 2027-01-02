using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="BusinessUnit"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class BusinessUnitConfiguration
{
    public static FoundgineModelBuilder ConfigureBusinessUnit(this FoundgineModelBuilder model) => model
        .Persistence<BusinessUnit>(p =>
        {
            p.ToTable("business_units");
            p.HasIndex(x => x.CompanyId);
        })
        .IdentityMap<BusinessUnit>();
}
