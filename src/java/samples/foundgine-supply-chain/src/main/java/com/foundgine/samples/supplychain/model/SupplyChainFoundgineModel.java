package com.foundgine.samples.supplychain.model;

import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.domain.Domain.*;

/** Single registration point for the starter's Foundgine model; {@link #build()} yields the metadata registry. */
public final class SupplyChainFoundgineModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        model.configure(SemanticConfigurations.SupplierSemantics.class);
        model.configure(SemanticConfigurations.WarehouseSemantics.class);
        model.configure(SemanticConfigurations.ProductSemantics.class);

        model.configure(PersistenceConfigurations.SupplierStorage.class);
        model.configure(PersistenceConfigurations.WarehouseStorage.class);
        model.configure(PersistenceConfigurations.ProductStorage.class);

        // The domain types double as storage types: every member maps to the member of the same name.
        model.identityMaps(Supplier.class, Warehouse.class, Product.class);

        SupplyChainAuthorizationConfiguration.configure(model);
    }
}

