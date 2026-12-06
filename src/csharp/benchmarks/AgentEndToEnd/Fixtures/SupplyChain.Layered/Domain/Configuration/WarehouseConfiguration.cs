using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Warehouse"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class WarehouseConfiguration
{
    public static FoundgineModelBuilder ConfigureWarehouse(this FoundgineModelBuilder model) => model
        .Persistence<WarehouseERP>(p =>
        {
            p.ToTable("warehouses").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("warehouse_id");
            p.Property(x => x.Name).HasColumnName("warehouse_name");
            p.Property(x => x.Location).HasColumnName("location");
        })
        .Configure<ConventionEntityMap<Warehouse, WarehouseERP>>();
}
