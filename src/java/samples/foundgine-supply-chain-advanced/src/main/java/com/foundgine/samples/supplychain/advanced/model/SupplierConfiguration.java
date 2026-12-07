package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.advanced.domain.Domain.*;

/** Foundgine configuration of {@link Supplier}: semantic relationships, persistence and the model-to-storage map. */
final class SupplierConfiguration {
    private SupplierConfiguration() {}

    static FoundgineModelRegistrar configureSupplier(FoundgineModelRegistrar model) {
        return model
                .semantic(Supplier.class, s -> {
                    s.hasAlias("Vendor", 95);
                    s.hasAlias("Seller", 90);
                    s.hasMinimumWeight(80);
                    s.hasDimension(Supplier::country).as("country");
                    s.hasDimension(Supplier::tenantId).as("tenant");
                    s.property(Supplier::country).hasAlias("State", 85);
                    s.hasMany("certifications", SupplierCertification.class);
                    s.hasMany("incidents", ComplianceIncident.class);
                    s.hasMany("purchaseOrders", PurchaseOrder.class);
                })
                .persistence(Supplier.class, p -> {
                    p.toTable("Supplier");
                    p.hasKey(Supplier::id);
                })
                .identityMap(Supplier.class);
    }
}
