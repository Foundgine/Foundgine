using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ProductionOutput"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class ProductionOutputConfiguration
{
    public static FoundgineModelBuilder ConfigureProductionOutput(this FoundgineModelBuilder model) => model
        .Persistence<ProductionOutput>(p => p.ToTable("production_outputs"))
        .IdentityMap<ProductionOutput>();
}
