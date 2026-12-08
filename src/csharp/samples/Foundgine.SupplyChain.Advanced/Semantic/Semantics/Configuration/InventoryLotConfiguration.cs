using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="InventoryLot"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class InventoryLotConfiguration
{
    public static FoundgineModelBuilder ConfigureInventoryLot(this FoundgineModelBuilder model) => model
        .Semantic<InventoryLot>(s => s
            .HasRelationship(x => x.Warehouse).To<Warehouse>().Named("warehouse"))
        .Persistence<InventoryLot>(p =>
        {
            p.ToTable("inventory");
            p.HasIndex(x => new { x.ProductId, x.WarehouseId });
        })
        .Authorization<SupplyChainActor>(auth => auth
            // A validated "warehouse" claim or host allow-list limits which rows can be read.
            .ClaimScope<InventoryLot>("warehouse", x => x.WarehouseId))
        .IdentityMap<InventoryLot>();
}
