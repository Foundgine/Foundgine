using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="PurchaseOrder"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class PurchaseOrderConfiguration
{
    public static FoundgineModelBuilder ConfigurePurchaseOrder(this FoundgineModelBuilder model) => model
        .Semantic<PurchaseOrder>(s =>
        {
            s.HasAlias("PO", 100);
            s.HasAlias("POs", 95);
            s.HasAlias("Buy", 90);
            s.HasAlias("Buys", 85);
            s.Property(x => x.ExpectedArrival).HasAlias("DueDate", 90);
            s.HasRelationship(x => x.Lines).To<PurchaseOrderLine>().Named("lines");
            s.HasRelationship(x => x.Shipments).To<Shipment>().Named("shipments");
            s.HasRelationship(x => x.Supplier).To<Supplier>().Named("supplier")
            .HasAlias("vendor", 85);
        })
        .Persistence<PurchaseOrder>(p =>
        {
            p.ToTable("purchase_orders");
            p.HasIndex(x => x.SupplierId);
            p.HasIndex(x => x.WarehouseId);
        })
        .Configure<FoundgineIdentityEntityMap<PurchaseOrder>>();
}
