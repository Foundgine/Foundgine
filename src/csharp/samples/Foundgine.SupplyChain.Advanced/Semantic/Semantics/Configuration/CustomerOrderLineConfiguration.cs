using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;

namespace Foundgine.SupplyChain.Advanced.Semantics.Configuration;

/// <summary>Foundgine configuration of <see cref="CustomerOrderLine"/>: semantic relationships, persistence and the model-to-storage map.</summary>
internal static class CustomerOrderLineConfiguration
{
    public static FoundgineModelBuilder ConfigureCustomerOrderLine(this FoundgineModelBuilder model) => model
        .Persistence<CustomerOrderLine>(p => p.ToTable("customer_order_lines"))
        .Configure<FoundgineIdentityEntityMap<CustomerOrderLine>>();
}
