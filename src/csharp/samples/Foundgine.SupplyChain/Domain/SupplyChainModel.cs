using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Domain.Configuration;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain;

/// <summary>
/// The Foundgine declaration of the starter. Each domain class is both the semantic model and the EF Core entity, so
/// there is no mapping layer. Everything about one entity (relationships, table and columns, identity map) lives in
/// <c>Configuration/&lt;Entity&gt;Configuration.cs</c>; this class only lists the entities, the two foreign keys whose
/// names do not follow the convention, and who may read what. Everything else is convention (entity names = type
/// names, keys = the mapped <c>Id</c>, foreign keys found by member name).
/// <code>MetadataRegistry registry = new SupplyChainModel().Build();</code>
/// </summary>
public class SupplyChainModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        model
            .ConfigureCustomer()
            .ConfigureSalesOrder()
            .ConfigureSalesOrderLine()
            .ConfigureCatalogProduct()
            .ConfigureSupplier()
            .ConfigureCategory()
            .ConfigureInventoryPosition()
            .ConfigureWarehouse()
            .ConfigureShipment()
            .ConfigureCarrier();

        // Foreign keys by convention, except the two whose names differ from the navigation or type name.
        model.Connection(connections =>
        {
            // One connection configures both directions; HasForeignKey selects the key on the target type.
            connections.HasRelationship<SalesOrder, SalesOrderLine>()
                .Using<SalesOrder, SalesOrderLine>()
                .HasForeignKey(l => l.OrderId)
                .References(o => o.Id);

            connections.HasRelationship<CatalogProduct, InventoryPosition>()
                .Using<CatalogProduct, InventoryPosition>()
                .HasForeignKey(i => i.ProductId)
                .References(p => p.Id);
        });

        // Semantic authorization declaration. The starter's application facade still performs its
        // actor/token/capability checks; this declaration makes the semantic role contract explicit
        // and keeps it available to generated authorization tooling and future protocol adapters.
        // CUSTOMER reads the catalog; every staff role reads the same set.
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
}

/// <summary>Trusted actor data projected from the authenticated host identity. <c>CustomerId</c> is bound only by hosts that declare the <c>customer_id</c> claim.</summary>
public sealed record SupplyChainActor(string ActorId, int CustomerId = 0);
