using Foundgine.Core.Semantic.Configuration;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="SalesOrderLine"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class SalesOrderLineConfiguration
{
    public static FoundgineModelBuilder ConfigureSalesOrderLine(this FoundgineModelBuilder model) => model
        .Semantic<SalesOrderLine>(s => s.HasRelationship(x => x.Product).To<CatalogProduct>())
        .Persistence<SalesOrderLine>(p =>
        {
            p.ToTable("order_items");
            p.Property(x => x.Id).HasColumnName("order_item_id");
            p.Property(x => x.OrderId).HasColumnName("order_id");
            p.Property(x => x.ProductId).HasColumnName("product_id");
            p.Property(x => x.Quantity).HasColumnName("quantity");
            p.Property(x => x.UnitPrice).HasColumnName("unit_price");
        })
        .Configure<IdentityEntityMap<SalesOrderLine>>();
}
