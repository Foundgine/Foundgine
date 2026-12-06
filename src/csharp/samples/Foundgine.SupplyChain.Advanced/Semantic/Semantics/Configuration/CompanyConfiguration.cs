using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Company"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CompanyConfiguration
{
    public static FoundgineModelBuilder ConfigureCompany(this FoundgineModelBuilder model) => model
        .Semantic<Company>(s => s.HasDimension(x => x.TenantId).As("tenant"))
        .Persistence<Company>(p => p.ToTable("companies"))
        .Configure<FoundgineIdentityEntityMap<Company>>();
}
