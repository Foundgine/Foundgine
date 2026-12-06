using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="InventoryMovement"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class InventoryMovementConfiguration
{
    public static FoundgineModelBuilder ConfigureInventoryMovement(this FoundgineModelBuilder model) => model
        .Semantic<InventoryMovement>(s => s.IsEvent(x => x.OccurredAt))
        .Persistence<InventoryMovement>(p =>
        {
            p.ToTable("inventory_movements");
            p.HasIndex(x => x.LotId);
        })
        .Configure<FoundgineIdentityEntityMap<InventoryMovement>>();
}
