package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link PurchaseOrderLine}: semantic relationships, persistence and the model-to-storage map. */
final class PurchaseOrderLineConfiguration {
    private PurchaseOrderLineConfiguration() {}

    static FoundgineModelRegistrar configurePurchaseOrderLine(FoundgineModelRegistrar model) {
        return model
                .semantic(PurchaseOrderLine.class, s -> s.hasOne("purchaseOrder", PurchaseOrder.class))
                .persistence(PurchaseOrderLine.class, p -> {
                    p.toTable("PurchaseOrderLine");
                    p.hasKey(PurchaseOrderLine::id);
                })
                .identityMap(PurchaseOrderLine.class);
    }
}
