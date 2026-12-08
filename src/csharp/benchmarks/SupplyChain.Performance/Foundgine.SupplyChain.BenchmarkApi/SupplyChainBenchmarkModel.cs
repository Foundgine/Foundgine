using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Domain;
using Foundgine.SupplyChain.Domain.Configuration;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.BenchmarkApi;

/// <summary>
/// The benchmark's Foundgine model: the starter's <see cref="SupplyChainModel"/> plus the Keycloak role contract of
/// this host, declared with the fluent authorization API. Replaces the hand-written
/// <c>WarrantSemanticAuthorizationPolicy</c> (allow-all plus one SalesOrder ownership predicate).
/// <para>
/// The roles and their grants mirror <c>Foundgine:Keycloak:RoleGrants</c> in <c>appsettings.json</c>. The signed
/// warrant still gates every capability; this declaration is the semantic policy behind it. It is deny-by-default
/// (an entity with no grant for the caller's roles is not readable), and the row rule on <see cref="SalesOrder"/>
/// binds to the trusted <c>customer_id</c> claim. A missing or non-numeric claim makes the predicate constant false,
/// so a customer without a valid claim reads no rows. The id is never taken from GraphQL input.
/// </para>
/// </summary>
public sealed class SupplyChainBenchmarkModel : SupplyChainModel
{
    public const string Customer = "sc-customer";
    public const string Operator = "sc-operator";
    public const string Analyst = "sc-analyst";
    public const string Manager = "sc-manager";

    public override void Configure(Foundgine.Core.Semantic.Configuration.FoundgineModelBuilder model)
    {
        base.Configure(model);

        // Declare Read before Create/Update on an entity: the builder rejects a Read that follows an operation grant.
        // Same actor type as the starter's declaration, so this is an additive overlay on it.
        model.Authorization<SupplyChainActor>(auth =>
        {
            auth.Claim(x => x.CustomerId, "customer_id");

            auth.Role(Customer)
                .Read<SalesOrder>((actor, order) => actor.CustomerId == order.CustomerId)
                .Create<SalesOrder>()
                .Read<SalesOrderLine>()
                .Create<SalesOrderLine>()
                .Read<CatalogProduct>()
                .Read<Shipment>();

            auth.Role(Operator)
                .Read<SalesOrder>()
                .Read<SalesOrderLine>()
                .Read<CatalogProduct>()
                .Read<Shipment>()
                .Update<Shipment>();

            auth.Role(Analyst)
                .Read<CatalogProduct>()
                .Read<Supplier>();

            auth.Role(Manager)
                .Read<SalesOrder>()
                .Read<SalesOrderLine>()
                .Read<CatalogProduct>()
                .Read<Supplier>()
                .Read<Shipment>()
                .Update<Shipment>();
        });
    }
}
