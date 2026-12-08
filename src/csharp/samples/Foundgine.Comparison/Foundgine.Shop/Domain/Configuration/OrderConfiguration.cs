using Foundgine.Core.Semantic.Configuration;
using Foundgine.Shop.Domain;

namespace Foundgine.Shop.Domain.Configuration;

public sealed class OrderSemanticConfiguration : FoundgineModelConfiguration<Order>
{
    public override void Configure(FoundgineModelBuilder<Order> model)
    {
        model.HasRelationship(x => x.Customer).To<Customer>().WithMany(x => x.Orders);
        model.HasRelationship(x => x.Lines).To<OrderLine>();
    }
}

public sealed class OrderPersistenceConfiguration : FoundginePersistenceConfiguration<Order>
{
    public override void Configure(FoundginePersistenceBuilder<Order> model)
    {
        model.ToTable("tbl_order");
        model.Property(x => x.Id).HasColumnName("ord_id");
        model.Property(x => x.CustomerId).HasColumnName("cust_id");
        model.Property(x => x.Status).HasColumnName("ord_status");
        model.Property(x => x.Total).HasColumnName("ord_total");
    }
}
