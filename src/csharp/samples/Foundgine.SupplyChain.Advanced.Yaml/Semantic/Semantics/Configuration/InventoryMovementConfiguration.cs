using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="InventoryMovement"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class InventoryMovementConfiguration
{
    public static FoundgineModelBuilder ConfigureInventoryMovement(this FoundgineModelBuilder model) => model
        .Persistence<InventoryMovement>(p =>
        {
            p.ToTable("inventory_movements");
            p.HasIndex(x => x.LotId);
        })
        .IdentityMap<InventoryMovement>();
}
