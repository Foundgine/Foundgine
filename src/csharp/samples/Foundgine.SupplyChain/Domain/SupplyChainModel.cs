using Foundgine.Core.Semantic.Configuration;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Domain.Models;

namespace Foundgine.SupplyChain.Domain;

/// <summary>
/// The supply-chain Foundgine model: the single registration point for the semantic model, the persistence
/// model and the relationship connections. Order does not matter.
/// <code>MetadataRegistry registry = new SupplyChainModel().Build();</code>
/// Each domain class is both semantic model and EF entity, so <see cref="IdentityEntityMap{T}"/> replaces the
/// model-to-storage mapping layer.
/// </summary>
public class SupplyChainModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        // Semantic: entity names (default = type name) and relationships
        model.Configure<CustomerModel>();
        model.Configure<SalesOrderModel>();
        model.Configure<SalesOrderLineModel>();
        model.Configure<CatalogProductModel>();
        model.Configure<InventoryPositionModel>();
        model.Configure<ShipmentModel>();

        // Persistence: table, key, columns
        model.Configure<CustomerTable>();
        model.Configure<SalesOrderTable>();
        model.Configure<SalesOrderLineTable>();
        model.Configure<CatalogProductTable>();
        model.Configure<SupplierTable>();
        model.Configure<CategoryTable>();
        model.Configure<InventoryPositionTable>();
        model.Configure<WarehouseTable>();
        model.Configure<ShipmentTable>();
        model.Configure<CarrierTable>();

        // Model == entity: identity maps (no mapping layer)
        model.Configure<IdentityEntityMap<Customer>>();
        model.Configure<IdentityEntityMap<SalesOrder>>();
        model.Configure<IdentityEntityMap<SalesOrderLine>>();
        model.Configure<IdentityEntityMap<CatalogProduct>>();
        model.Configure<IdentityEntityMap<Supplier>>();
        model.Configure<IdentityEntityMap<Category>>();
        model.Configure<IdentityEntityMap<InventoryPosition>>();
        model.Configure<IdentityEntityMap<Warehouse>>();
        model.Configure<IdentityEntityMap<Shipment>>();
        model.Configure<IdentityEntityMap<Carrier>>();

        // Relationship -> foreign key
        model.Configure<SupplyChainConnections>();

        // Semantic authorization declaration. The starter's application facade still performs its
        // actor/token/capability checks; this declaration makes the semantic role contract explicit
        // and keeps it available to generated authorization tooling and future protocol adapters.
        model.Authorization<SupplyChainActor>(auth =>
        {
            auth.Claim(x => x.ActorId, "sub");

            auth.Role("CUSTOMER")
                .Read<CatalogProduct>();

            auth.Role("ANALYST")
                .Read<Supplier>()
                .Read<Warehouse>()
                .Read<CatalogProduct>()
                .Read<Customer>()
                .Read<SalesOrder>()
                .Read<SalesOrderLine>()
                .Read<InventoryPosition>()
                .Read<Shipment>();

            auth.Role("WAREHOUSE_OPERATOR")
                .Read<Supplier>()
                .Read<Warehouse>()
                .Read<CatalogProduct>()
                .Read<Customer>()
                .Read<SalesOrder>()
                .Read<SalesOrderLine>()
                .Read<InventoryPosition>()
                .Read<Shipment>();

            auth.Role("SUPPLY_CHAIN_MANAGER")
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
