using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Warehouse"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class WarehouseConfiguration
{
    public static FoundgineModelBuilder ConfigureWarehouse(this FoundgineModelBuilder model) => model
        .Persistence<Warehouse>(p =>
        {
            p.ToTable("warehouses");
            p.HasIndex(x => x.BusinessUnitId);
        })
        .IdentityMap<Warehouse>();
}
