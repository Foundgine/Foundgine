using Foundgine.Core.Semantic.Configuration;
using Foundgine.Shop.Domain;

namespace Foundgine.Shop.Domain.Configuration;

public sealed class ProductPersistenceConfiguration : FoundginePersistenceConfiguration<Product>
{
    public override void Configure(FoundginePersistenceBuilder<Product> model)
    {
        model.ToTable("tbl_product");
        model.Property(x => x.Id).HasColumnName("prod_id");
        model.Property(x => x.Sku).HasColumnName("prod_sku");
        model.Property(x => x.Name).HasColumnName("prod_title");
        model.Property(x => x.Price).HasColumnName("list_price");
    }
}
