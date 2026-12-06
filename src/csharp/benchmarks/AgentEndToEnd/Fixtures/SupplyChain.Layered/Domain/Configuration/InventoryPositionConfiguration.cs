using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="InventoryPosition"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class InventoryPositionConfiguration
{
    public static FoundgineModelBuilder ConfigureInventoryPosition(this FoundgineModelBuilder model) => model
        .Semantic<InventoryPosition>(s => s.HasRelationship(x => x.Warehouse).To<Warehouse>())
        .Persistence<InventoryPositionERP>(p =>
        {
            p.ToTable("inventory").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("inventory_id");
            p.Property(x => x.WarehouseId).HasColumnName("warehouse_id");
            p.Property(x => x.ProductId).HasColumnName("product_id");
            p.Property(x => x.QuantityOnHand).HasColumnName("quantity_on_hand");
            p.Property(x => x.ReorderLevel).HasColumnName("reorder_level");
        })
        .Configure<ConventionEntityMap<InventoryPosition, InventoryPositionERP>>();
}
