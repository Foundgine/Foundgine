package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link InventoryLot}: semantic relationships, persistence and the model-to-storage map. */
final class InventoryLotConfiguration {
    private InventoryLotConfiguration() {}

    static FoundgineModelRegistrar configureInventoryLot(FoundgineModelRegistrar model) {
        return model
                .semantic(InventoryLot.class, s -> s.hasOne("warehouse", Warehouse.class))
                .persistence(InventoryLot.class, InventoryLotConfiguration::storage)
                .identityMap(InventoryLot.class);
    }

    /** Storage declaration of {@link InventoryLot}. Shared with {@link AdvancedPhysicalSchemaModel}, which projects only the physical tables. */
    static void storage(FoundginePersistenceBuilder<InventoryLot> p) {
        p.toTable("inventory_lots");
        p.hasKey(InventoryLot::id);
        p.property(InventoryLot::id).hasColumnName("lot_id").hasColumnType("integer").isRequired();
        p.property(InventoryLot::warehouseId).hasColumnName("warehouse_id").hasColumnType("integer").isRequired();
        p.property(InventoryLot::productId).hasColumnName("product_id").hasColumnType("integer").isRequired();
        p.property(InventoryLot::onHand).hasColumnName("on_hand").hasPrecision(18, 2).isRequired();
        p.property(InventoryLot::reserved).hasColumnName("reserved").hasPrecision(18, 2).hasDefault("0").isRequired();
        p.property(InventoryLot::quarantined).hasColumnName("quarantined").hasPrecision(18, 2).hasDefault("0").isRequired();
        p.property(InventoryLot::receivedOn).hasColumnName("received_on").hasColumnType("date").isRequired();
        p.hasIndex("ix_inventory_lots_product_warehouse", InventoryLot::productId, InventoryLot::warehouseId);
        p.hasForeignKey("fk_inventory_lots_warehouse", "warehouses", "warehouse_id", "NO_ACTION", "NO_ACTION", InventoryLot::warehouseId);
        p.hasForeignKey("fk_inventory_lots_product", "products", "product_id", "NO_ACTION", "NO_ACTION", InventoryLot::productId);
        p.hasCheck("ck_inventory_lots_on_hand", "on_hand >= 0");
        p.hasCheck("ck_inventory_lots_reserved", "reserved >= 0");
        p.hasCheck("ck_inventory_lots_quarantined", "quarantined >= 0");
    }
}
