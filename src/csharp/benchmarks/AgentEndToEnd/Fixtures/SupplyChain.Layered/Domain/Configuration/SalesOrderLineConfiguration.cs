using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="SalesOrderLine"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class SalesOrderLineConfiguration
{
    public static FoundgineModelBuilder ConfigureSalesOrderLine(this FoundgineModelBuilder model) => model
        .Semantic<SalesOrderLine>(s => s.HasRelationship(x => x.Product).To<CatalogProduct>())
        .Persistence<SalesOrderLineERP>(p =>
        {
            p.ToTable("order_items").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("order_item_id");
            p.Property(x => x.OrderId).HasColumnName("order_id");
            p.Property(x => x.ProductId).HasColumnName("product_id");
            p.Property(x => x.Quantity).HasColumnName("quantity");
            p.Property(x => x.UnitPrice).HasColumnName("unit_price");
        })
        .Configure<ConventionEntityMap<SalesOrderLine, SalesOrderLineERP>>();
}
