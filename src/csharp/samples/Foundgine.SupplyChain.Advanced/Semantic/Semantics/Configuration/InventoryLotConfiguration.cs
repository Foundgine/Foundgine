using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="InventoryLot"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class InventoryLotConfiguration
{
    public static FoundgineModelBuilder ConfigureInventoryLot(this FoundgineModelBuilder model) => model
        .Semantic<InventoryLot>(s => s.HasRelationship(x => x.Warehouse).To<Warehouse>().Named("warehouse"))
        .Persistence<InventoryLot>(p =>
        {
            p.ToTable("inventory");
            p.HasIndex(x => x.ProductId);
        })
        .Configure<FoundgineIdentityEntityMap<InventoryLot>>();
}
