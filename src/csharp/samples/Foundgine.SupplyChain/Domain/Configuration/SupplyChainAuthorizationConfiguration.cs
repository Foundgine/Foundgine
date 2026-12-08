using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain.Configuration;

/// <summary>Shared role and trusted-actor declarations for the Supply Chain starter.</summary>
public static class SupplyChainAuthorizationConfiguration
{
    public static FoundgineModelBuilder ConfigureSupplyChainAuthorization(this FoundgineModelBuilder model) =>
        model.Authorization<SupplyChainActor>(auth =>
        {
            auth.Claim(x => x.ActorId, "sub");

            auth.Role("CUSTOMER").Read<CatalogProduct>();

            foreach (var staff in new[] { "ANALYST", "WAREHOUSE_OPERATOR", "SUPPLY_CHAIN_MANAGER" })
                auth.Role(staff)
                    .Read<Supplier>()
                    .Read<Warehouse>()
                    .Read<CatalogProduct>()
                    .Read<Customer>()
                    .Read<SalesOrder>()
                    .Read<SalesOrderLine>()
                    .Read<InventoryPosition>()
                    .Read<Shipment>();
        });
}

/// <summary>Trusted actor data projected from the authenticated host identity.</summary>
public sealed record SupplyChainActor(string ActorId, int CustomerId = 0);
