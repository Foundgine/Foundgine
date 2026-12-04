package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/**
 * Single registration point for the Advanced Supply Chain model. {@link #build()} produces the
 * metadata registry the semantic model, planner and providers consume.
 */
public final class SupplyChainFoundgineModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        model.configure(SemanticConfigurations.CompanySemantics.class);
        model.configure(SemanticConfigurations.BusinessUnitSemantics.class);
        model.configure(SemanticConfigurations.WarehouseSemantics.class);
        model.configure(SemanticConfigurations.SupplierSemantics.class);
        model.configure(SemanticConfigurations.SupplierSiteSemantics.class);
        model.configure(SemanticConfigurations.SupplierCertificationSemantics.class);
        model.configure(SemanticConfigurations.ProductSemantics.class);
        model.configure(SemanticConfigurations.ProductComponentSemantics.class);
        model.configure(SemanticConfigurations.PurchaseOrderSemantics.class);
        model.configure(SemanticConfigurations.PurchaseOrderLineSemantics.class);
        model.configure(SemanticConfigurations.ShipmentSemantics.class);
        model.configure(SemanticConfigurations.InventoryLotSemantics.class);
        model.configure(SemanticConfigurations.CustomerOrderSemantics.class);
        model.configure(SemanticConfigurations.CustomerOrderLineSemantics.class);
        model.configure(SemanticConfigurations.InventoryMovementSemantics.class);
        model.configure(SemanticConfigurations.ProductionOutputSemantics.class);
        model.configure(SemanticConfigurations.ComplianceIncidentSemantics.class);

        model.configure(PersistenceConfigurations.CompanyStorage.class);
        model.configure(PersistenceConfigurations.BusinessUnitStorage.class);
        model.configure(PersistenceConfigurations.WarehouseStorage.class);
        model.configure(PersistenceConfigurations.SupplierStorage.class);
        model.configure(PersistenceConfigurations.SupplierSiteStorage.class);
        model.configure(PersistenceConfigurations.SupplierCertificationStorage.class);
        model.configure(PersistenceConfigurations.ProductStorage.class);
        model.configure(PersistenceConfigurations.ProductComponentStorage.class);
        model.configure(PersistenceConfigurations.PurchaseOrderStorage.class);
        model.configure(PersistenceConfigurations.PurchaseOrderLineStorage.class);
        model.configure(PersistenceConfigurations.ShipmentStorage.class);
        model.configure(PersistenceConfigurations.InventoryLotStorage.class);
        model.configure(PersistenceConfigurations.CustomerOrderStorage.class);
        model.configure(PersistenceConfigurations.CustomerOrderLineStorage.class);
        model.configure(PersistenceConfigurations.InventoryMovementStorage.class);
        model.configure(PersistenceConfigurations.ProductionOutputStorage.class);
        model.configure(PersistenceConfigurations.ComplianceIncidentStorage.class);
        model.configure(PersistenceConfigurations.CustomerRowStorage.class);
        model.configure(PersistenceConfigurations.OrderRowStorage.class);
        model.configure(PersistenceConfigurations.OrderItemRowStorage.class);
        model.configure(PersistenceConfigurations.OrderAllocationRowStorage.class);
        model.configure(PersistenceConfigurations.IdempotencyRowStorage.class);
        model.configure(PersistenceConfigurations.CancellationIdempotencyRowStorage.class);
        model.configure(PersistenceConfigurations.SupplierRowStorage.class);
        model.configure(PersistenceConfigurations.PurchaseOrderRowStorage.class);

        model.configure(EntityMaps.CompanyMap.class);
        model.configure(EntityMaps.BusinessUnitMap.class);
        model.configure(EntityMaps.WarehouseMap.class);
        model.configure(EntityMaps.SupplierMap.class);
        model.configure(EntityMaps.SupplierSiteMap.class);
        model.configure(EntityMaps.SupplierCertificationMap.class);
        model.configure(EntityMaps.ProductMap.class);
        model.configure(EntityMaps.ProductComponentMap.class);
        model.configure(EntityMaps.PurchaseOrderMap.class);
        model.configure(EntityMaps.PurchaseOrderLineMap.class);
        model.configure(EntityMaps.ShipmentMap.class);
        model.configure(EntityMaps.InventoryLotMap.class);
        model.configure(EntityMaps.CustomerOrderMap.class);
        model.configure(EntityMaps.CustomerOrderLineMap.class);
        model.configure(EntityMaps.InventoryMovementMap.class);
        model.configure(EntityMaps.ProductionOutputMap.class);
        model.configure(EntityMaps.ComplianceIncidentMap.class);

        model.configure(SupplyChainConnections.class);
        model.configure(SupplyChainModelConnections.class);

        // Fluent authorization declaration shared with the C# sample. Relationship names are explicit
        // because these immutable record models intentionally have no persistence navigation properties.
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
