using Foundgine.Core.Semantic.Configuration;
using Foundgine.Shop.Domain;

namespace Foundgine.Shop.Domain.Configuration;

public sealed class CustomerPersistenceConfiguration : FoundginePersistenceConfiguration<Customer>
{
    public override void Configure(FoundginePersistenceBuilder<Customer> model)
    {
        model.ToTable("tbl_customer");
        model.Property(x => x.Id).HasColumnName("cust_id");
        model.Property(x => x.FirstName).HasColumnName("first_nm");
        model.Property(x => x.LastName).HasColumnName("last_nm");
        model.Property(x => x.Email).HasColumnName("email_addr");
    }
}
