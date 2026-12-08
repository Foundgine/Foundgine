using Foundgine.Core.Semantic.Configuration;
using Foundgine.Shop.Domain;

namespace Foundgine.Shop.Domain.Configuration;

public sealed class OrderLineSemanticConfiguration : FoundgineModelConfiguration<OrderLine>
{
    public override void Configure(FoundgineModelBuilder<OrderLine> model) =>
        model.HasRelationship(x => x.Product).To<Product>();
}

public sealed class OrderLinePersistenceConfiguration : FoundginePersistenceConfiguration<OrderLine>
{
    public override void Configure(FoundginePersistenceBuilder<OrderLine> model)
    {
        model.ToTable("tbl_order_line");
        model.Property(x => x.Id).HasColumnName("line_id");
        model.Property(x => x.OrderId).HasColumnName("ord_id");
        model.Property(x => x.ProductId).HasColumnName("prod_id");
        model.Property(x => x.Quantity).HasColumnName("qty");
        model.Property(x => x.UnitPrice).HasColumnName("unit_price");
    }
}
