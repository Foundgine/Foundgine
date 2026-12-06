using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="ProductionOutput"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ProductionOutputConfiguration
{
    public static FoundgineModelBuilder ConfigureProductionOutput(this FoundgineModelBuilder model) => model
        .Semantic<ProductionOutput>(s => s.IsEvent())
        .Persistence<ProductionOutput>(p => p.ToTable("production_outputs"))
        .Configure<FoundgineIdentityEntityMap<ProductionOutput>>();
}
