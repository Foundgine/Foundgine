package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.semantic.configuration.FieldNaming;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/**
 * Single registration point for the Advanced Supply Chain model. {@link #build()} produces the
 * metadata registry the semantic model, planner and providers consume.
 */
public final class SupplyChainFoundgineModel extends FoundgineModel {
    private final int productContractVersion;

    /** The model the running application serves: Product contract version 1. */
    public SupplyChainFoundgineModel() {
        this(1);
    }

    /**
     * The model with the given Product contract version (1 or 2). Structure is shared; only the Product semantic
     * overlay differs. An unsupported version is rejected by {@link #build()}.
     */
    public SupplyChainFoundgineModel(int productContractVersion) {
        this.productContractVersion = productContractVersion;
    }

    @Override
    public void configure(FoundgineModelRegistrar model) {
        // PascalCase field vocabulary for every semantic model.
        model.hasFieldNaming(FieldNaming.PASCAL_CASE);

        CompanyConfiguration.configureCompany(model);
        BusinessUnitConfiguration.configureBusinessUnit(model);
        WarehouseConfiguration.configureWarehouse(model);
        SupplierConfiguration.configureSupplier(model);
        SupplierSiteConfiguration.configureSupplierSite(model);
        SupplierCertificationConfiguration.configureSupplierCertification(model);
        ProductConfiguration.configureProduct(model, productContractVersion);
        ProductComponentConfiguration.configureProductComponent(model);
        PurchaseOrderConfiguration.configurePurchaseOrder(model);
        PurchaseOrderLineConfiguration.configurePurchaseOrderLine(model);
        ShipmentConfiguration.configureShipment(model);
        InventoryLotConfiguration.configureInventoryLot(model);
        CustomerOrderConfiguration.configureCustomerOrder(model);
        CustomerOrderLineConfiguration.configureCustomerOrderLine(model);
        InventoryMovementConfiguration.configureInventoryMovement(model);
        ProductionOutputConfiguration.configureProductionOutput(model);
        ComplianceIncidentConfiguration.configureComplianceIncident(model);
        ProductConfiguration.configureProductComponentOverlay(model);
        TransactionalTablesConfiguration.configureTransactionalTables(model);

        // Physical connections: which keys join each pair of related entities.
        model.connection(connections -> {
            connections.hasRelationship(Warehouse.class, InventoryLot.class)
                    .using(Warehouse.class, InventoryLot.class)
                    .hasForeignKey(InventoryLot::warehouseId)
                    .references(Warehouse::id);

            connections.hasRelationship(Supplier.class, SupplierCertification.class)
                    .using(Supplier.class, SupplierCertification.class)
                    .hasForeignKey(SupplierCertification::supplierId)
                    .references(Supplier::id);

            connections.hasRelationship(Supplier.class, ComplianceIncident.class)
                    .using(Supplier.class, ComplianceIncident.class)
                    .hasForeignKey(ComplianceIncident::supplierId)
                    .references(Supplier::id);

            connections.hasRelationship(Supplier.class, PurchaseOrder.class)
                    .using(Supplier.class, PurchaseOrder.class)
                    .hasForeignKey(PurchaseOrder::supplierId)
                    .references(Supplier::id);

            connections.hasRelationship(Product.class, ProductComponent.class, "components")
                    .using(Product.class, ProductComponent.class)
                    .hasForeignKey(ProductComponent::parentProductId)
                    .references(Product::id);

            connections.hasRelationship(Product.class, PurchaseOrderLine.class)
                    .using(Product.class, PurchaseOrderLine.class)
                    .hasForeignKey(PurchaseOrderLine::productId)
                    .references(Product::id);

            connections.hasRelationship(Product.class, ProductComponent.class, "usedInComponents")
                    .using(Product.class, ProductComponent.class)
                    .hasForeignKey(ProductComponent::componentProductId)
                    .references(Product::id);

            connections.hasRelationship(PurchaseOrder.class, PurchaseOrderLine.class)
                    .using(PurchaseOrder.class, PurchaseOrderLine.class)
                    .hasForeignKey(PurchaseOrderLine::purchaseOrderId)
                    .references(PurchaseOrder::id);

            connections.hasRelationship(PurchaseOrder.class, Shipment.class)
                    .using(PurchaseOrder.class, Shipment.class)
                    .hasForeignKey(Shipment::purchaseOrderId)
                    .references(PurchaseOrder::id);

            connections.hasRelationship(CustomerOrder.class, CustomerOrderLine.class)
                    .using(CustomerOrder.class, CustomerOrderLine.class)
                    .hasForeignKey(CustomerOrderLine::customerOrderId)
                    .references(CustomerOrder::id);

            connections.hasRelationship(Warehouse.class, BusinessUnit.class)
                    .using(Warehouse.class, BusinessUnit.class)
                    .hasForeignKeyOnSource(Warehouse::businessUnitId)
                    .references(BusinessUnit::id);
        });
        model.configure(SupplyChainModelConnections.class);

        // Relationship names are explicit because these immutable record models intentionally have no persistence
        // navigation properties.
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .claim(AuthorizationActor::tenantId, "tenant_id")
                .role("CUSTOMER")
                    .read(Product.class);
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .role("ANALYST")
                    .read(Company.class)
                    .read(BusinessUnit.class)
                    .readWhere(Warehouse.class, AuthorizationActor::tenantId, Warehouse::tenantId)
                    .readWhere(Supplier.class, AuthorizationActor::tenantId, Supplier::tenantId)
                    .read(SupplierSite.class)
                    .read(SupplierCertification.class)
                    .read(Product.class)
                    .read(ProductComponent.class)
                    .read(PurchaseOrder.class)
                    .read(PurchaseOrderLine.class)
                    .read(Shipment.class)
                    .read(InventoryLot.class)
                    .read(CustomerOrder.class)
                    .read(CustomerOrderLine.class)
                    .read(InventoryMovement.class)
                    .read(ProductionOutput.class)
                    .read(ComplianceIncident.class)
                    .relationshipRead(Supplier.class, "certifications")
                    .relationshipRead(Supplier.class, "incidents")
                    .relationshipRead(Supplier.class, "purchaseOrders")
                    .relationshipRead(Warehouse.class, "inventory")
                    .relationshipRead(Warehouse.class, "businessUnit")
                    .fields(InventoryLot.class, f -> f.exclude(InventoryLot::quarantined));
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .role("WAREHOUSE_OPERATOR")
                    .read(Company.class)
                    .read(BusinessUnit.class)
                    .readWhere(Warehouse.class, AuthorizationActor::tenantId, Warehouse::tenantId)
                    .readWhere(Supplier.class, AuthorizationActor::tenantId, Supplier::tenantId)
                    .read(SupplierSite.class)
                    .read(SupplierCertification.class)
                    .read(Product.class)
                    .read(ProductComponent.class)
                    .read(PurchaseOrder.class)
                    .read(PurchaseOrderLine.class)
                    .read(Shipment.class)
                    .read(InventoryLot.class)
                    .read(CustomerOrder.class)
                    .read(CustomerOrderLine.class)
                    .read(InventoryMovement.class)
                    .read(ProductionOutput.class)
                    .update(InventoryLot.class)
                    .relationshipRead(Supplier.class, "certifications")
                    .relationshipRead(Supplier.class, "purchaseOrders")
                    .relationshipRead(Warehouse.class, "inventory")
                    .relationshipRead(Warehouse.class, "businessUnit")
                    .fields(Supplier.class, f -> f.exclude(Supplier::riskScore))
                    .fieldWrite(InventoryLot.class, InventoryLot::onHand)
                    .fieldWrite(InventoryLot.class, InventoryLot::reserved);
        FoundgineAuthorization.authorization(model, AuthorizationActor.class)
                .role("SUPPLY_CHAIN_MANAGER")
                    .read(Company.class)
                    .read(BusinessUnit.class)
                    .readWhere(Warehouse.class, AuthorizationActor::tenantId, Warehouse::tenantId)
                    .readWhere(Supplier.class, AuthorizationActor::tenantId, Supplier::tenantId)
                    .read(SupplierSite.class)
                    .read(SupplierCertification.class)
                    .read(Product.class)
                    .read(ProductComponent.class)
                    .read(PurchaseOrder.class)
                    .read(PurchaseOrderLine.class)
                    .read(Shipment.class)
                    .read(InventoryLot.class)
                    .read(CustomerOrder.class)
                    .read(CustomerOrderLine.class)
                    .read(InventoryMovement.class)
                    .read(ProductionOutput.class)
                    .read(ComplianceIncident.class)
                    .create(InventoryLot.class)
                    .update(InventoryLot.class)
                    .delete(InventoryLot.class)
                    .update(Warehouse.class)
                    .update(Supplier.class)
                    .update(Product.class)
                    .update(ProductComponent.class)
                    .update(PurchaseOrder.class)
                    .update(PurchaseOrderLine.class)
                    .update(CustomerOrder.class)
                    .relationshipRead(Supplier.class, "certifications")
                    .relationshipRead(Supplier.class, "incidents")
                    .relationshipRead(Supplier.class, "purchaseOrders")
                    .relationshipRead(Warehouse.class, "inventory")
                    .relationshipRead(Warehouse.class, "businessUnit")
                    .fieldWrite(InventoryLot.class, InventoryLot::onHand)
                    .fieldWrite(InventoryLot.class, InventoryLot::reserved)
                    .relationshipWrite(Warehouse.class, "businessUnit")
                    .relationshipWrite(Warehouse.class, "inventory")
                    .relationshipWrite(Supplier.class, "certifications")
                    .relationshipWrite(Supplier.class, "incidents")
                    .relationshipWrite(Supplier.class, "purchaseOrders")
                    .relationshipWrite(Product.class, "components")
                    .relationshipWrite(Product.class, "purchaseOrderLines")
                    .relationshipWrite(Product.class, "usedInComponents")
                    .relationshipWrite(ProductComponent.class, "componentProduct")
                    .relationshipWrite(PurchaseOrder.class, "lines")
                    .relationshipWrite(PurchaseOrder.class, "shipments")
                    .relationshipWrite(PurchaseOrder.class, "supplier")
                    .relationshipWrite(PurchaseOrderLine.class, "purchaseOrder")
                    .relationshipWrite(InventoryLot.class, "warehouse")
                    .relationshipWrite(CustomerOrder.class, "lines")
                    .capability(InventoryLot.class, "inventory.reconcile", c -> c
                            .requiresEvidence("reason")
                            .requiresEvidence("change_ticket"));
    }
}

/** Trusted tenant claim projected from the authenticated host identity. */
record AuthorizationActor(String tenantId) {}
