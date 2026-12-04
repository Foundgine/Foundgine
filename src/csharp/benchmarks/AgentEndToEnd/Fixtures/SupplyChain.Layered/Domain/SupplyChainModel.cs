using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Domain.Models;
using Foundgine.SupplyChain.Domain.Storage;

namespace Foundgine.SupplyChain.Domain;

/// <summary>
/// The layered supply-chain Foundgine model: the single registration point for the semantic model, the ERP storage
/// rows, the model-to-row maps and the relationship connections. Order does not matter.
/// <code>MetadataRegistry registry = new SupplyChainModel().Build();</code>
/// This replaces the attribute declarations ([FoundgineModel], [FoundgineEntity], [FoundgineField],
/// [FoundgineRelationship], [FoundgineModelEntityMap]) and the source-generated metadata they produced.
/// </summary>
public sealed class SupplyChainModel : FoundgineModel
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

        // Persistence: ERP table, key and column names
        model.Configure<CustomerERPTable>();
        model.Configure<SalesOrderERPTable>();
        model.Configure<SalesOrderLineERPTable>();
        model.Configure<CatalogProductERPTable>();
        model.Configure<SupplierERPTable>();
        model.Configure<CategoryERPTable>();
        model.Configure<InventoryPositionERPTable>();
        model.Configure<WarehouseERPTable>();
        model.Configure<ShipmentERPTable>();
        model.Configure<CarrierERPTable>();

        // Model -> ERP row maps
        model.Configure<ConventionEntityMap<Customer, CustomerERP>>();
        model.Configure<ConventionEntityMap<SalesOrder, SalesOrderERP>>();
        model.Configure<ConventionEntityMap<SalesOrderLine, SalesOrderLineERP>>();
        model.Configure<ConventionEntityMap<CatalogProduct, CatalogProductERP>>();
        model.Configure<ConventionEntityMap<Supplier, SupplierERP>>();
        model.Configure<ConventionEntityMap<Category, CategoryERP>>();
        model.Configure<ConventionEntityMap<InventoryPosition, InventoryPositionERP>>();
        model.Configure<ConventionEntityMap<Warehouse, WarehouseERP>>();
        model.Configure<ConventionEntityMap<Shipment, ShipmentERP>>();
        model.Configure<ConventionEntityMap<Carrier, CarrierERP>>();

        // Relationship -> foreign key
        model.Configure<SupplyChainConnections>();
    }
}
