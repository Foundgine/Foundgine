package com.foundgine.samples.supplychain.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.domain.Domain.*;

/**
 * Foundgine configuration of {@link Warehouse}: semantics (names, aliases, dimensions), storage (table, columns, keys,
 * indexes: the source of the database schema, see foundgine-migrations) and the model-to-storage map, in one chain.
 */
final class WarehouseConfiguration {
    private WarehouseConfiguration() {}

    static FoundgineModelRegistrar configureWarehouse(FoundgineModelRegistrar model) {
        return model
                .semantic(Warehouse.class, s -> {
                    s.hasDimension(Warehouse::businessUnitId).as("businessUnit");
                    s.hasDimension(Warehouse::tenantId).as("tenant");
                })
                .persistence(Warehouse.class, WarehouseConfiguration::storage)
                .identityMap(Warehouse.class);
    }

    /** Storage declaration of {@link Warehouse}. Shared with {@link SimplePhysicalSchemaModel}, which projects only the tables. */
    static void storage(FoundginePersistenceBuilder<Warehouse> p) {
        p.toTable("warehouses");
        p.hasKey(Warehouse::id);
        p.property(Warehouse::id).hasColumnName("warehouse_id");
        p.property(Warehouse::businessUnitId).hasColumnName("business_unit_id");
        p.property(Warehouse::name).hasColumnName("warehouse_name").hasMaxLength(100).isRequired();
        p.property(Warehouse::tenantId).hasColumnName("tenant_id").hasMaxLength(50).isRequired();
        p.hasIndex(Warehouse::tenantId);
    }
}
