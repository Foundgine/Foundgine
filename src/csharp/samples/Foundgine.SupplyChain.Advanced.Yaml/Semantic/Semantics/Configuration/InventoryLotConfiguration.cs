using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="InventoryLot"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class InventoryLotConfiguration
{
    public static FoundgineModelBuilder ConfigureInventoryLot(this FoundgineModelBuilder model) => model
        .Persistence<InventoryLot>(p =>
        {
            p.ToTable("inventory");
            p.HasIndex(x => new { x.ProductId, x.WarehouseId });
        })
        .IdentityMap<InventoryLot>();
}
