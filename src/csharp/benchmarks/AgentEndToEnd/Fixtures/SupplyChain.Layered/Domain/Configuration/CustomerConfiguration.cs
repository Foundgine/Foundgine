using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Foundgine configuration of <see cref="Customer"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CustomerConfiguration
{
    public static FoundgineModelBuilder ConfigureCustomer(this FoundgineModelBuilder model) => model
        .Semantic<Customer>(s => s.HasRelationship(x => x.Orders).To<SalesOrder>())
        .Persistence<CustomerERP>(p =>
        {
            p.ToTable("customers").HasKey(x => x.Id);
            p.Property(x => x.Id).HasColumnName("customer_id");
            p.Property(x => x.FirstName).HasColumnName("first_name");
            p.Property(x => x.LastName).HasColumnName("last_name");
            p.Property(x => x.Email).HasColumnName("email");
        })
        .Configure<ConventionEntityMap<Customer, CustomerERP>>();
}
