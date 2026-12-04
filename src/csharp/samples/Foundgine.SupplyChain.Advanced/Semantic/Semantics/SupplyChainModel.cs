using Foundgine.Core.Semantic.Configuration;
using Foundgine.SupplyChain.Advanced.Domain;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Advanced.Semantics.Configuration;

namespace Foundgine.SupplyChain.Advanced.Semantics;

/// <summary>
/// Single registration point for the Supply Chain model: semantic configuration,
/// persistence configuration, identity entity maps and connections. <c>Build()</c> validates the
/// whole set and produces the metadata registry the rest of the sample consumes.
/// </summary>
public sealed class SupplyChainModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        // Semantic model. SupplierCertification, Shipment and CustomerOrderLine need nothing beyond their type name,
        // so their entity map alone defines them.
        model.Configure<CompanyModelConfiguration>();
        model.Configure<BusinessUnitModelConfiguration>();
        model.Configure<WarehouseModelConfiguration>();
        model.Configure<SupplierModelConfiguration>();
        model.Configure<SupplierSiteModelConfiguration>();
        model.Configure<ProductModelConfiguration>();
        model.Configure<ProductComponentModelConfiguration>();
        model.Configure<PurchaseOrderModelConfiguration>();
        model.Configure<PurchaseOrderLineModelConfiguration>();
        model.Configure<InventoryLotModelConfiguration>();
        model.Configure<CustomerOrderModelConfiguration>();
        model.Configure<InventoryMovementModelConfiguration>();
        model.Configure<ProductionOutputModelConfiguration>();
        model.Configure<ComplianceIncidentModelConfiguration>();

        // Persistence model
        model.Configure<CompanyPersistenceConfiguration>();
        model.Configure<BusinessUnitPersistenceConfiguration>();
        model.Configure<WarehousePersistenceConfiguration>();
        model.Configure<SupplierPersistenceConfiguration>();
        model.Configure<SupplierSitePersistenceConfiguration>();
        model.Configure<SupplierCertificationPersistenceConfiguration>();
        model.Configure<ProductPersistenceConfiguration>();
        model.Configure<ProductComponentPersistenceConfiguration>();
        model.Configure<PurchaseOrderPersistenceConfiguration>();
        model.Configure<PurchaseOrderLinePersistenceConfiguration>();
        model.Configure<ShipmentPersistenceConfiguration>();
        model.Configure<InventoryLotPersistenceConfiguration>();
        model.Configure<CustomerOrderPersistenceConfiguration>();
        model.Configure<CustomerOrderLinePersistenceConfiguration>();
        model.Configure<InventoryMovementPersistenceConfiguration>();
        model.Configure<ProductionOutputPersistenceConfiguration>();
        model.Configure<ComplianceIncidentPersistenceConfiguration>();

        // Model-to-persistence mapping. The domain records are also the storage shape, so every member maps to the
        // member of the same name (FoundgineIdentityEntityMap, i.e. map.Convention()); nothing to write per entity.
        model.Configure<FoundgineIdentityEntityMap<Company>>();
        model.Configure<FoundgineIdentityEntityMap<BusinessUnit>>();
        model.Configure<FoundgineIdentityEntityMap<Warehouse>>();
        model.Configure<FoundgineIdentityEntityMap<Supplier>>();
        model.Configure<FoundgineIdentityEntityMap<SupplierSite>>();
        model.Configure<FoundgineIdentityEntityMap<SupplierCertification>>();
        model.Configure<FoundgineIdentityEntityMap<Product>>();
        model.Configure<FoundgineIdentityEntityMap<ProductComponent>>();
        model.Configure<FoundgineIdentityEntityMap<PurchaseOrder>>();
        model.Configure<FoundgineIdentityEntityMap<PurchaseOrderLine>>();
        model.Configure<FoundgineIdentityEntityMap<Shipment>>();
        model.Configure<FoundgineIdentityEntityMap<InventoryLot>>();
        model.Configure<FoundgineIdentityEntityMap<CustomerOrder>>();
        model.Configure<FoundgineIdentityEntityMap<CustomerOrderLine>>();
        model.Configure<FoundgineIdentityEntityMap<InventoryMovement>>();
        model.Configure<FoundgineIdentityEntityMap<ProductionOutput>>();
        model.Configure<FoundgineIdentityEntityMap<ComplianceIncident>>();

        // Relationships to physical keys
        model.Configure<SupplyChainConnections>();

        // Model-to-entity connections with field maps and authorization
        model.Configure<SupplyChainModelConnections>();

        // Declarative authorization contract. The host still validates client claims before projecting
        // them into authorization. Optional multi-warehouse allow-lists are applied by the runtime adapter
        // only after validation; the adapter can narrow these declared grants but cannot add permissions.
        model.Authorization<SupplyChainActor>(auth =>
        {
            auth.Claim(x => x.TenantId, "tenant_id");

            auth.Role("Customer").Read<Product>();

            auth.Role("Analyst")
                .Read<Company>()
                .Read<BusinessUnit>()
                .Read<Warehouse>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Supplier>((actor, row) => actor.TenantId == row.TenantId)
                .Read<SupplierSite>()
                .Read<SupplierCertification>()
                .Read<Product>()
                .Read<ProductComponent>()
                .Read<PurchaseOrder>()
                .Read<PurchaseOrderLine>()
                .Read<Shipment>()
                .Read<InventoryLot>()
                .Read<CustomerOrder>()
                .Read<CustomerOrderLine>()
                .Read<InventoryMovement>()
                .Read<ProductionOutput>()
                .Read<ComplianceIncident>()
                .RelationshipRead<Supplier>("certifications")
                .RelationshipRead<Supplier>("incidents")
                .RelationshipRead<Supplier>("purchaseOrders")
                .RelationshipRead<Warehouse>("inventory")
                .RelationshipRead<Warehouse>("businessUnit")
                .Fields<InventoryLot>(f => f.Exclude(x => x.Quarantined));

            auth.Role("WarehouseOperator")
                .Read<Company>()
                .Read<BusinessUnit>()
                .Read<Warehouse>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Supplier>((actor, row) => actor.TenantId == row.TenantId)
                .Read<SupplierSite>()
                .Read<SupplierCertification>()
                .Read<Product>()
                .Read<ProductComponent>()
                .Read<PurchaseOrder>()
                .Read<PurchaseOrderLine>()
                .Read<Shipment>()
                .Read<InventoryLot>()
                .Read<CustomerOrder>()
                .Read<CustomerOrderLine>()
                .Read<InventoryMovement>()
                .Read<ProductionOutput>()
                .Update<InventoryLot>()
                .RelationshipRead<Supplier>("certifications")
                .RelationshipRead<Supplier>("purchaseOrders")
                .RelationshipRead<Warehouse>("inventory")
                .RelationshipRead<Warehouse>("businessUnit")
                .Fields<Supplier>(f => f.Exclude(x => x.RiskScore))
                .FieldWrite<InventoryLot, decimal>(x => x.OnHand)
                .FieldWrite<InventoryLot, decimal>(x => x.Reserved);

            auth.Role("SupplyChainManager")
                .Read<Company>()
                .Read<BusinessUnit>()
                .Read<Warehouse>((actor, row) => actor.TenantId == row.TenantId)
                .Read<Supplier>((actor, row) => actor.TenantId == row.TenantId)
                .Read<SupplierSite>()
                .Read<SupplierCertification>()
                .Read<Product>()
                .Read<ProductComponent>()
                .Read<PurchaseOrder>()
                .Read<PurchaseOrderLine>()
                .Read<Shipment>()
                .Read<InventoryLot>()
                .Read<CustomerOrder>()
                .Read<CustomerOrderLine>()
                .Read<InventoryMovement>()
                .Read<ProductionOutput>()
                .Read<ComplianceIncident>()
                .Create<InventoryLot>()
                .Update<InventoryLot>()
                .Delete<InventoryLot>()
                .Update<Warehouse>()
                .Update<Supplier>()
                .Update<Product>()
                .Update<ProductComponent>()
                .Update<PurchaseOrder>()
                .Update<PurchaseOrderLine>()
                .Update<CustomerOrder>()
                .RelationshipRead<Supplier>("certifications")
                .RelationshipRead<Supplier>("incidents")
                .RelationshipRead<Supplier>("purchaseOrders")
                .RelationshipRead<Warehouse>("inventory")
                .RelationshipRead<Warehouse>("businessUnit")
                .FieldWrite<InventoryLot, decimal>(x => x.OnHand)
                .FieldWrite<InventoryLot, decimal>(x => x.Reserved)
                .RelationshipWrite<Warehouse>("businessUnit")
                .RelationshipWrite<Warehouse>("inventory")
                .RelationshipWrite<Supplier>("certifications")
                .RelationshipWrite<Supplier>("incidents")
                .RelationshipWrite<Supplier>("purchaseOrders")
                .RelationshipWrite<Product>("components")
                .RelationshipWrite<Product>("purchaseOrderLines")
                .RelationshipWrite<Product>("usedInComponents")
                .RelationshipWrite<ProductComponent>("componentProduct")
                .RelationshipWrite<PurchaseOrder>("lines")
                .RelationshipWrite<PurchaseOrder>("shipments")
                .RelationshipWrite<PurchaseOrder>("supplier")
                .RelationshipWrite<PurchaseOrderLine>("purchaseOrder")
                .RelationshipWrite<InventoryLot>("warehouse")
                .RelationshipWrite<CustomerOrder>("lines")
                .Capability<InventoryLot>("inventory.reconcile", c => c
                    .RequiresEvidence("reason")
                    .RequiresEvidence("change_ticket"));
        });
    }
}

/// <summary>Trusted actor data projected from the authenticated host identity.</summary>
public sealed record SupplyChainActor(string TenantId);
