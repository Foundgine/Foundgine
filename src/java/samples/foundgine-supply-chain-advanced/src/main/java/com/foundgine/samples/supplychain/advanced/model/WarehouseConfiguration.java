package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link Warehouse}: semantic relationships, persistence and the model-to-storage map. */
final class WarehouseConfiguration {
    private WarehouseConfiguration() {}

    static FoundgineModelRegistrar configureWarehouse(FoundgineModelRegistrar model) {
        return model
                .semantic(Warehouse.class, s -> {
                    s.hasDimension(Warehouse::businessUnitId).as("businessUnit");
                    s.hasDimension(Warehouse::tenantId).as("tenant");
                    s.hasMany("inventory", InventoryLot.class);
                    s.hasOne("businessUnit", BusinessUnit.class);
                })
                .persistence(Warehouse.class, WarehouseConfiguration::storage)
                .identityMap(Warehouse.class);
    }

    /** Storage declaration of {@link Warehouse}. Shared with {@link AdvancedPhysicalSchemaModel}, which projects only the physical tables. */
    static void storage(FoundginePersistenceBuilder<Warehouse> p) {
        p.toTable("warehouses");
        p.hasKey(Warehouse::id);
        p.property(Warehouse::id).hasColumnName("warehouse_id").hasColumnType("integer").isRequired();
        p.property(Warehouse::name).hasColumnName("warehouse_name").hasMaxLength(120).isRequired();
        p.property(Warehouse::businessUnitId).hasColumnName("business_unit_id").hasColumnType("integer").isRequired();
        p.property(Warehouse::tenantId).hasColumnName("tenant_id").hasMaxLength(80).isRequired();
    }
}
