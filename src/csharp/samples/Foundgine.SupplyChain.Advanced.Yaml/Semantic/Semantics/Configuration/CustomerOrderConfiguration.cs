using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Yaml.Domain;

namespace Foundgine.SupplyChain.Advanced.Yaml.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="CustomerOrder"/>: semantic relationships, persistence and the model-to-storage map.</summary>
public static partial class CustomerOrderConfiguration
{
    public static FoundgineModelBuilder ConfigureCustomerOrder(this FoundgineModelBuilder model) => model
        .Persistence<CustomerOrder>(p => p.ToTable("customer_orders"))
        .IdentityMap<CustomerOrder>();
}
