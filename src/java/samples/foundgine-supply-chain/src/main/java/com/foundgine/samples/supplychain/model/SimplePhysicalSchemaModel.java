package com.foundgine.samples.supplychain.model;

import com.foundgine.core.semantic.configuration.FoundgineModel;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.samples.supplychain.domain.Domain.*;

/**
 * Physical-schema projection of the starter Supply Chain model.
 *
 * The application model also registers semantic configurations and entity maps. Migration
 * generation intentionally compiles only persistence configurations, so only the three owned
 * relational tables become database objects. Table and column declarations remain centralized in
 * the per-entity {@code storage} methods; this class does not duplicate schema definitions.
 */
public final class SimplePhysicalSchemaModel extends FoundgineModel {
    @Override
    public void configure(FoundgineModelRegistrar model) {
        model.persistence(Supplier.class, SupplierConfiguration::storage)
                .persistence(Warehouse.class, WarehouseConfiguration::storage)
                .persistence(Product.class, ProductConfiguration::storage);
    }
}
