package com.foundgine.samples.supplychain.model;

import com.foundgine.core.semantic.configuration.*;
import com.foundgine.samples.supplychain.domain.Domain.*;

/**
 * Foundgine configuration of {@link Product}: semantics (names, aliases, dimensions), storage (table, columns, keys,
 * indexes: the source of the database schema, see foundgine-migrations) and the model-to-storage map, in one chain.
 */
final class ProductConfiguration {
    private ProductConfiguration() {}

    static FoundgineModelRegistrar configureProduct(FoundgineModelRegistrar model) {
        return model
                .semantic(Product.class, s -> {
                    s.hasDimension(Product::category).as("category");
                })
                .persistence(Product.class, ProductConfiguration::storage)
                .identityMap(Product.class);
    }

    /** Storage declaration of {@link Product}. Shared with {@link SimplePhysicalSchemaModel}, which projects only the tables. */
    static void storage(FoundginePersistenceBuilder<Product> p) {
        p.toTable("products");
        p.hasKey(Product::id);
        p.property(Product::id).hasColumnName("product_id");
        p.property(Product::sku).hasColumnName("sku").hasMaxLength(50).isRequired();
        p.property(Product::name).hasColumnName("product_name").hasMaxLength(100).isRequired();
        p.property(Product::category).hasColumnName("category").hasMaxLength(50).isRequired();
        p.property(Product::safetyStock).hasColumnName("safety_stock").hasPrecision(10, 2).isRequired();
        p.hasUniqueIndex(Product::sku);
    }
}
