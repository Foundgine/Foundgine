using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="Warehouse"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class WarehouseConfiguration
{
    public static FoundgineModelBuilder ConfigureWarehouse(this FoundgineModelBuilder model) => model
        .Semantic<Warehouse>(s =>
        {
            s.HasDimension(x => x.BusinessUnitId).As("businessUnit");
            s.HasDimension(x => x.TenantId).As("tenant");
            s.HasRelationship(x => x.BusinessUnit).To<BusinessUnit>().Named("businessUnit");
            s.HasRelationship(x => x.Inventory).To<InventoryLot>().Named("inventory");
        })
        .Persistence<Warehouse>(p =>
        {
            p.ToTable("warehouses");
            p.HasIndex(x => x.BusinessUnitId);
        })
        .Configure<FoundgineIdentityEntityMap<Warehouse>>();
}
