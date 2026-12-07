package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.RelationshipCardinality;
import com.foundgine.core.semantic.SemanticConstraint;
import com.foundgine.core.semantic.SemanticFieldCapabilities;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.core.semantic.configuration.FoundginePersistenceBuilder;
import com.foundgine.core.semantic.configuration.FoundgineSemanticEntityBuilder;
import com.foundgine.samples.supplychain.advanced.domain.Domain.Product;
import com.foundgine.samples.supplychain.advanced.domain.Domain.ProductComponent;
import com.foundgine.samples.supplychain.advanced.domain.Domain.PurchaseOrderLine;
import java.math.BigDecimal;

/** The versioned Product contract, declared inline in the fluent model. */
final class ProductConfiguration {
    private ProductConfiguration() {}

    /** The Product contract the running application serves. Same as {@link #configureProductV1}. */
    static FoundgineModelRegistrar configureProduct(FoundgineModelRegistrar model) {
        return configureProductV1(model);
    }

    /** Product contract of the given version (1 or 2). */
    static FoundgineModelRegistrar configureProduct(FoundgineModelRegistrar model, int version) {
        return switch (version) {
            case 1 -> configureProductV1(model);
            case 2 -> configureProductV2(model);
            default -> throw new IllegalArgumentException(
                    "Supported Product contract versions are 1 and 2, got " + version + ".");
        };
    }

    /** Version 1 of the Product contract. */
    static FoundgineModelRegistrar configureProductV1(FoundgineModelRegistrar model) {
        return configureProductStructure(model).semanticOverlay(
                Product.class,
                e -> overlay(e, new String[] {"Item", "Item2"}, "^[A-Z0-9-]{3,32}$", null));
    }

    /** Version 2: one more alias, a wider SKU pattern and an upper bound on safety stock. Structure is shared with v1. */
    static FoundgineModelRegistrar configureProductV2(FoundgineModelRegistrar model) {
        return configureProductStructure(model).semanticOverlay(
                Product.class,
                e -> overlay(e, new String[] {"Item", "Item2", "Goods"}, "^[A-Z0-9-]{3,64}$", new BigDecimal("100000")));
    }

    /** Structure shared by every version of Product: dimensions, relationships, persistence and the identity map. */
    static FoundgineModelRegistrar configureProductStructure(FoundgineModelRegistrar model) {
        return model
                .semantic(Product.class, s -> {
                    s.hasDimension(Product::category).as("category");
                    s.hasMany("components", ProductComponent.class);
                    s.hasMany("purchaseOrderLines", PurchaseOrderLine.class);
                    s.hasMany("usedInComponents", ProductComponent.class);
                })
                .persistence(Product.class, ProductConfiguration::storage)
                .identityMap(Product.class);
    }

    /** Storage declaration of {@link Product}. Shared with {@link AdvancedPhysicalSchemaModel}, which projects only the physical tables. */
    static void storage(FoundginePersistenceBuilder<Product> p) {
        p.toTable("products");
        p.hasKey(Product::id);
        p.property(Product::id).hasColumnName("product_id").hasColumnType("integer").isRequired();
        p.property(Product::sku).hasColumnName("sku").hasMaxLength(50).isRequired();
        p.property(Product::name).hasColumnName("product_name").hasMaxLength(120).isRequired();
        p.property(Product::category).hasColumnName("category").hasMaxLength(80).isRequired();
        p.property(Product::safetyStock).hasColumnName("safety_stock").hasPrecision(18, 2).isRequired();
        p.property(Product::unitPrice).hasColumnName("unit_price").hasPrecision(18, 2).isRequired();
        p.hasUniqueIndex("products_sku_key", Product::sku);
        p.hasCheck("ck_products_unit_price", "unit_price >= 0");
    }

    /**
     * The ProductComponent overlay is not versioned, but the Product overlay's {@code components} relationship targets
     * it, so it is declared with every version.
     */
    static FoundgineModelRegistrar configureProductComponentOverlay(FoundgineModelRegistrar model) {
        return model.semanticOverlay(
                ProductComponent.class,
                e ->
                        e.identity(ProductComponent::parentProductId)
                                .field(ProductComponent::parentProductId)
                                .field(ProductComponent::componentProductId)
                                .field(
                                        ProductComponent::quantityPerParent,
                                        (byte) (SemanticFieldCapabilities.DEFAULT | SemanticFieldCapabilities.WRITABLE))
                                .constraint(
                                        ProductComponent::quantityPerParent,
                                        SemanticConstraint.range(BigDecimal.ZERO, null))
                                .relationship("componentProduct", EntityId.create("Product"), RelationshipCardinality.ONE));
    }

    // The hand-authored semantic overlay: application meaning (aliases, constraints, capabilities, typed relationships)
    // on top of the structure discovered from the model. Versions differ only in the arguments.
    private static void overlay(
            FoundgineSemanticEntityBuilder<Product> e, String[] aliases, String skuPattern, BigDecimal maxSafetyStock) {
        e.aliases(aliases)
                .identity(Product::id)
                .field(Product::id)
                .field(Product::sku)
                .fieldAlias(Product::sku, "PartNumber")
                .constraint(Product::sku, SemanticConstraint.pattern(skuPattern))
                .field(Product::name)
                .field(Product::category)
                .field(
                        Product::safetyStock,
                        (byte) (SemanticFieldCapabilities.DEFAULT | SemanticFieldCapabilities.WRITABLE))
                .constraint(Product::safetyStock, SemanticConstraint.range(BigDecimal.ZERO, maxSafetyStock))
                .relationship("components", EntityId.create("ProductComponent"), RelationshipCardinality.MANY);
    }
}
