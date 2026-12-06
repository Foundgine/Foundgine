using Foundgine.Core.Semantic.Configuration;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Shipment"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class ShipmentConfiguration
{
    public static FoundgineModelBuilder ConfigureShipment(this FoundgineModelBuilder model) => model
        .Semantic<Shipment>(s =>
        {
            s.HasRelationship(x => x.Order).To<SalesOrder>();
            s.HasRelationship(x => x.Carrier).To<Carrier>();
            s.HasRelationship(x => x.Warehouse).To<Warehouse>();
        })
        .Persistence<Shipment>(p =>
        {
            p.ToTable("shipments");
            p.Property(x => x.Id).HasColumnName("shipment_id");
            p.Property(x => x.OrderId).HasColumnName("order_id");
            p.Property(x => x.CarrierId).HasColumnName("carrier_id");
            p.Property(x => x.WarehouseId).HasColumnName("warehouse_id");
            p.Property(x => x.TrackingNumber).HasColumnName("tracking_number");
            p.Property(x => x.Status).HasColumnName("shipping_status");
        })
        .Configure<IdentityEntityMap<Shipment>>();
}
