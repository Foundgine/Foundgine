using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Company"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class CompanyConfiguration
{
    public static FoundgineModelBuilder ConfigureCompany(this FoundgineModelBuilder model) => model
        .Persistence<Company>(p => p.ToTable("companies"))
        .IdentityMap<Company>();
}
