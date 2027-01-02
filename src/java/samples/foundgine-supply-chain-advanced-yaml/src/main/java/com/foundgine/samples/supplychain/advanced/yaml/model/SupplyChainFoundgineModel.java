package com.foundgine.samples.supplychain.advanced.yaml.model;

import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.advanced.yaml.domain.Domain.*;
import static com.foundgine.samples.supplychain.advanced.yaml.domain.DomainModels.*;

/**
 * Single registration point for the Advanced Supply Chain model. YAML-generated semantic and authorization
 * adapters are composed with host persistence and connection mappings. {@link #build()} produces the metadata
 * registry the semantic model, planner and providers consume.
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

        // The domain records double as storage types: every member maps to the member of the same name.
        model.identityMaps(
                Company.class, BusinessUnit.class, Warehouse.class, Supplier.class, SupplierSite.class,
                SupplierCertification.class, Product.class, ProductComponent.class, PurchaseOrder.class,
                PurchaseOrderLine.class, Shipment.class, InventoryLot.class, CustomerOrder.class,
                CustomerOrderLine.class, InventoryMovement.class, ProductionOutput.class,
                ComplianceIncident.class
        );

        model.configure(SupplyChainConnections.class);
        model.configure(SupplyChainModelConnections.class);

        // YAML is the single semantic authority: fields, aliases, dimensions, event markers, thresholds,
        // relationships, constraints and integration metadata are compiled directly at startup. Host code
        // retains only persistence mappings, identity maps and physical connection traversals.
        var yaml = SupplyChainYamlConfiguration.compile(productContractVersion);
        model.semanticOverlay(overlay -> overlay.overlay(yaml.semanticModel()));
        model.integrationMetadata(yaml.integrationMetadata());

        // Role grants, actor claim bindings, row filters, field/relationship permissions and
        // named capabilities are generated from the shared codegen/input/supply-chain/definitions/advanced/authorization.yaml.
        SupplyChainAuthorizationConfiguration.configure(model);
    }
}

/** Trusted tenant claim projected from the authenticated host identity. */
record AuthorizationActor(String tenantId) {}
