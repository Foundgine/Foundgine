package com.foundgine.samples.supplychain.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.domain.Domain.*;

/**
 * Foundgine configuration of {@link Supplier}: semantics (names, aliases, dimensions), storage (table, columns, keys,
 * indexes: the source of the database schema, see foundgine-migrations) and the model-to-storage map, in one chain.
 */
final class SupplierConfiguration {
    private SupplierConfiguration() {}

    static FoundgineModelRegistrar configureSupplier(FoundgineModelRegistrar model) {
        return model
                .semantic(Supplier.class, s -> {
                    s.hasAlias("Vendor", 95);
                    s.hasAlias("Seller", 90);
                    s.hasDimension(Supplier::country).as("country");
                    s.hasDimension(Supplier::tenantId).as("tenant");
                })
                .persistence(Supplier.class, SupplierConfiguration::storage)
                .identityMap(Supplier.class);
    }

    /** Storage declaration of {@link Supplier}. Shared with {@link SimplePhysicalSchemaModel}, which projects only the tables. */
    static void storage(FoundginePersistenceBuilder<Supplier> p) {
        p.toTable("suppliers");
        p.hasKey(Supplier::id);
        p.property(Supplier::id).hasColumnName("supplier_id");
        p.property(Supplier::name).hasColumnName("supplier_name").hasMaxLength(100).isRequired();
        p.property(Supplier::country).hasColumnName("country").hasMaxLength(2).isRequired();
        p.property(Supplier::riskScore).hasColumnName("risk_score").hasPrecision(5, 2).isRequired();
        p.property(Supplier::tenantId).hasColumnName("tenant_id").hasMaxLength(50).isRequired();
        p.hasIndex(Supplier::tenantId);
    }
}
