using Foundgine.Core.Semantic.Configuration;
using Foundgine.Runtime.Authorization;
using Foundgine.SupplyChain.Advanced.Domain;
using Foundgine.SupplyChain.Advanced.Semantics.Configuration;

namespace Foundgine.SupplyChain.Advanced.Semantics;

/// <summary>
/// Single registration point for the Supply Chain model. Each entity's semantic configuration, persistence
/// configuration and identity entity map live in <c>Configuration/&lt;Entity&gt;Configuration.cs</c>; this class
/// lists the entities, the connections and the authorization contract. <c>Build()</c> validates the whole set and
/// produces the metadata registry the rest of the sample consumes.
/// </summary>
public sealed class SupplyChainModel(int version = 1) : FoundgineModel
{
    /// <summary>The contract version this model builds (1 or 2). Register each as its own labelled model.</summary>
    public int Version { get; } = version is 1 or 2
        ? version
        : throw new ArgumentOutOfRangeException(nameof(version), version, "Supported Supply Chain contract versions are 1 and 2.");

    public override void Configure(FoundgineModelBuilder model)
    {
        model
            .ConfigureCompany()
            .ConfigureBusinessUnit()
            .ConfigureWarehouse()
            .ConfigureSupplier()
            .ConfigureSupplierSite()
            .ConfigureSupplierCertification()
            .ConfigureProduct(Version)
            .ConfigureProductComponent()
            .ConfigurePurchaseOrder()
            .ConfigurePurchaseOrderLine()
            .ConfigureShipment()
            .ConfigureInventoryLot()
            .ConfigureCustomerOrder()
            .ConfigureCustomerOrderLine()
            .ConfigureInventoryMovement()
            .ConfigureProductionOutput()
            .ConfigureComplianceIncident();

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
