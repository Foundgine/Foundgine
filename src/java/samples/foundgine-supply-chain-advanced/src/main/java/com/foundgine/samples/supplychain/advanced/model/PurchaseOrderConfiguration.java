package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link PurchaseOrder}: semantic relationships, persistence and the model-to-storage map. */
final class PurchaseOrderConfiguration {
    private PurchaseOrderConfiguration() {}

    static FoundgineModelRegistrar configurePurchaseOrder(FoundgineModelRegistrar model) {
        return model
                .semantic(PurchaseOrder.class, s -> {
                    s.hasAlias("PO", 100);
                    s.hasAlias("POs", 95);
                    s.hasAlias("Buy", 90);
                    s.hasAlias("Buys", 85);
                    s.property(PurchaseOrder::expectedArrival).hasAlias("DueDate", 90);
                    s.property(PurchaseOrder::supplierId).hasAlias("vendor", 85);
                    s.hasMany("lines", PurchaseOrderLine.class);
                    s.hasOne("supplier", Supplier.class)
                            .hasAlias("vendor", 85);
                    s.hasMany("shipments", Shipment.class);
                })
                .persistence(PurchaseOrder.class, p -> {
                    p.toTable("PurchaseOrder");
                    p.hasKey(PurchaseOrder::id);
                })
                .identityMap(PurchaseOrder.class);
    }
}
