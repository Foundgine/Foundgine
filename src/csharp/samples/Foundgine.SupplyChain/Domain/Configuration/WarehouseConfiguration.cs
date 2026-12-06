using Foundgine.Core.Semantic.Configuration;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Warehouse"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class WarehouseConfiguration
{
    public static FoundgineModelBuilder ConfigureWarehouse(this FoundgineModelBuilder model) => model
        .Persistence<Warehouse>(p =>
        {
            p.ToTable("warehouses");
            p.Property(x => x.Id).HasColumnName("warehouse_id");
            p.Property(x => x.Name).HasColumnName("warehouse_name");
            p.Property(x => x.Location).HasColumnName("location");
        })
        .Configure<IdentityEntityMap<Warehouse>>();
}
