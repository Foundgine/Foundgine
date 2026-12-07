package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/**
 * Physical-schema projection of the Advanced model. It deliberately registers only the eleven PostgreSQL tables owned by
 * the Advanced V1 database. All declarations are shared with the application model (the per-entity {@code storage}
 * methods and {@link TransactionalTablesConfiguration}); this class is a projection, not a second set of definitions.
 */
public final class AdvancedPhysicalSchemaModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        model.persistence(Warehouse.class, WarehouseConfiguration::storage)
                .persistence(Product.class, ProductConfiguration::storage)
                .persistence(InventoryLot.class, InventoryLotConfiguration::storage);
        TransactionalTablesConfiguration.configureTransactionalTables(model);
    }
}
