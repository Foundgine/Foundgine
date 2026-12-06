using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="SalesOrder"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class SalesOrderConfiguration
{
    public static FoundgineModelBuilder ConfigureSalesOrder(this FoundgineModelBuilder model) => model
        .Semantic<SalesOrder>(s =>
        {
            s.HasRelationship(x => x.Lines).To<SalesOrderLine>();
            s.HasRelationship(x => x.Shipments).To<Shipment>();
        })
        .Persistence<SalesOrderERP>(p =>
        {
            p.ToTable("orders").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("order_id");
            p.Property(x => x.CustomerId).HasColumnName("customer_id");
            p.Property(x => x.Status).HasColumnName("status");
            p.Property(x => x.TotalAmount).HasColumnName("total_amount");
        })
        .Configure<ConventionEntityMap<SalesOrder, SalesOrderERP>>();
}
