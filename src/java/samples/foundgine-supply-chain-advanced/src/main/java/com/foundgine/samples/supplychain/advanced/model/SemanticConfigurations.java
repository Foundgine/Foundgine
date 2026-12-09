package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Fluent semantic extensions: entity names, field naming, dimensions and event markers. YAML owns aliases and direct relationships. */
final class SemanticConfigurations {
    private SemanticConfigurations() {}

    static final class CompanySemantics extends FoundgineModelConfiguration<Company> {
        @Override
        public void configure(FoundgineModelBuilder<Company> model) {
            model.toEntity("Company");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasDimension(Company::tenantId).as("tenant");
        }
    }

    static final class BusinessUnitSemantics extends FoundgineModelConfiguration<BusinessUnit> {
        @Override
        public void configure(FoundgineModelBuilder<BusinessUnit> model) {
            model.toEntity("BusinessUnit");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasDimension(BusinessUnit::companyId).as("company");
        }
    }

    static final class WarehouseSemantics extends FoundgineModelConfiguration<Warehouse> {
        @Override
        public void configure(FoundgineModelBuilder<Warehouse> model) {
            model.toEntity("Warehouse");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasDimension(Warehouse::businessUnitId).as("businessUnit");
            model.hasDimension(Warehouse::tenantId).as("tenant");
            // Records have no navigation members, so relationships are declared by name; the physical keys are in SupplyChainConnections.
            model.hasMany("inventory", InventoryLot.class).withOne("warehouse");
            model.hasOne("businessUnit", BusinessUnit.class);
        }
    }

    static final class SupplierSemantics extends FoundgineModelConfiguration<Supplier> {
        @Override
        public void configure(FoundgineModelBuilder<Supplier> model) {
            model.toEntity("Supplier");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasMinimumWeight(80);
            model.hasDimension(Supplier::country).as("country");
            model.hasDimension(Supplier::tenantId).as("tenant");
            model.property(Supplier::country).hasAlias("State", 85);
            model.property(Supplier::name).hasAlias("TradingName", 80);
            model.hasMany("certifications", SupplierCertification.class);
            model.hasMany("incidents", ComplianceIncident.class);
            model.hasMany("purchaseOrders", PurchaseOrder.class).withOne("supplier");
        }
    }

    static final class SupplierSiteSemantics extends FoundgineModelConfiguration<SupplierSite> {
        @Override
        public void configure(FoundgineModelBuilder<SupplierSite> model) {
            model.toEntity("SupplierSite");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasDimension(SupplierSite::country).as("country");
        }
    }

    static final class SupplierCertificationSemantics extends FoundgineModelConfiguration<SupplierCertification> {
        @Override
        public void configure(FoundgineModelBuilder<SupplierCertification> model) {
            model.toEntity("SupplierCertification");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    static final class ProductSemantics extends FoundgineModelConfiguration<Product> {
        @Override
        public void configure(FoundgineModelBuilder<Product> model) {
            model.toEntity("Product");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasDimension(Product::category).as("category");
            model.hasMany("components", ProductComponent.class);
            model.hasMany("usedInComponents", ProductComponent.class).withOne("componentProduct");
            model.hasMany("purchaseOrderLines", PurchaseOrderLine.class);
        }
    }

    static final class ProductComponentSemantics extends FoundgineModelConfiguration<ProductComponent> {
        @Override
        public void configure(FoundgineModelBuilder<ProductComponent> model) {
            model.toEntity("ProductComponent");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    static final class PurchaseOrderSemantics extends FoundgineModelConfiguration<PurchaseOrder> {
        @Override
        public void configure(FoundgineModelBuilder<PurchaseOrder> model) {
            model.toEntity("PurchaseOrder");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.property(PurchaseOrder::expectedArrival).hasAlias("DueDate", 90);
            model.property(PurchaseOrder::supplierId).hasAlias("vendor", 85);
            model.hasMany("lines", PurchaseOrderLine.class).withOne("purchaseOrder");
            model.hasMany("shipments", Shipment.class);
        }
    }

    static final class PurchaseOrderLineSemantics extends FoundgineModelConfiguration<PurchaseOrderLine> {
        @Override
        public void configure(FoundgineModelBuilder<PurchaseOrderLine> model) {
            model.toEntity("PurchaseOrderLine");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    static final class ShipmentSemantics extends FoundgineModelConfiguration<Shipment> {
        @Override
        public void configure(FoundgineModelBuilder<Shipment> model) {
            model.toEntity("Shipment");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    static final class InventoryLotSemantics extends FoundgineModelConfiguration<InventoryLot> {
        @Override
        public void configure(FoundgineModelBuilder<InventoryLot> model) {
            model.toEntity("InventoryLot");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    static final class CustomerOrderSemantics extends FoundgineModelConfiguration<CustomerOrder> {
        @Override
        public void configure(FoundgineModelBuilder<CustomerOrder> model) {
            model.toEntity("CustomerOrder");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.hasMany("lines", CustomerOrderLine.class);
        }
    }

    static final class CustomerOrderLineSemantics extends FoundgineModelConfiguration<CustomerOrderLine> {
        @Override
        public void configure(FoundgineModelBuilder<CustomerOrderLine> model) {
            model.toEntity("CustomerOrderLine");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
        }
    }

    static final class InventoryMovementSemantics extends FoundgineModelConfiguration<InventoryMovement> {
        @Override
        public void configure(FoundgineModelBuilder<InventoryMovement> model) {
            model.toEntity("InventoryMovement");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.isEvent(InventoryMovement::occurredAt);
        }
    }

    static final class ProductionOutputSemantics extends FoundgineModelConfiguration<ProductionOutput> {
        @Override
        public void configure(FoundgineModelBuilder<ProductionOutput> model) {
            model.toEntity("ProductionOutput");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.isEvent();
        }
    }

    static final class ComplianceIncidentSemantics extends FoundgineModelConfiguration<ComplianceIncident> {
        @Override
        public void configure(FoundgineModelBuilder<ComplianceIncident> model) {
            model.toEntity("ComplianceIncident");
            model.hasFieldNaming(FieldNaming.PASCAL_CASE);
            model.isEvent(ComplianceIncident::occurredOn);
        }
    }
}
