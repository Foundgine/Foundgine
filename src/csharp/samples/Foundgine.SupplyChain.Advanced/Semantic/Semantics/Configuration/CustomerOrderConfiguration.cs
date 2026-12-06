using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="CustomerOrder"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CustomerOrderConfiguration
{
    public static FoundgineModelBuilder ConfigureCustomerOrder(this FoundgineModelBuilder model) => model
        .Semantic<CustomerOrder>(s => s.HasRelationship(x => x.Lines).To<CustomerOrderLine>().Named("lines"))
        .Persistence<CustomerOrder>(p => p.ToTable("customer_orders"))
        .Configure<FoundgineIdentityEntityMap<CustomerOrder>>();
}
