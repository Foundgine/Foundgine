package com.foundgine.samples.supplychain.advanced.model;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.RelationshipCardinality;
import com.foundgine.core.semantic.SemanticConstraint;
import com.foundgine.core.semantic.SemanticFieldCapabilities;
import com.foundgine.core.semantic.configuration.FoundgineModelRegistrar;
import com.foundgine.core.semantic.configuration.FoundgineSemanticEntityBuilder;
import com.foundgine.samples.supplychain.advanced.domain.Domain.Product;
import com.foundgine.samples.supplychain.advanced.domain.Domain.ProductComponent;
import java.math.BigDecimal;

/**
 * The versioned Product field contract, declared inline in the fluent model; entity aliases and relationships are YAML-owned. Mirrors the C# {@code ProductConfiguration}
 * ({@code ConfigureProductV1()} / {@code ConfigureProductV2()}): the structure (dimensions, relationships, persistence)
 * is shared and each version differs only in the arguments of the semantic overlay.
 */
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
        return model.semanticOverlay(
                Product.class,
                e -> overlay(e, "^[A-Z0-9-]{3,32}$", null));
    }

    /** Version 2: one more alias, a wider SKU pattern and an upper bound on safety stock. Structure is shared with v1. */
    static FoundgineModelRegistrar configureProductV2(FoundgineModelRegistrar model) {
        return model.semanticOverlay(
                Product.class,
                e -> overlay(e, "^[A-Z0-9-]{3,64}$", new BigDecimal("100000")));
    }

    /**
     * The ProductComponent overlay is not versioned; YAML declares its semantic relationship to Product.
     */
    static FoundgineModelRegistrar configureProductComponent(FoundgineModelRegistrar model) {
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
                                        SemanticConstraint.range(BigDecimal.ZERO, null)));
    }

    // The hand-authored field overlay: field alias, constraints and capabilities on top of YAML topology and discovered structure.
    private static void overlay(
            FoundgineSemanticEntityBuilder<Product> e, String skuPattern, BigDecimal maxSafetyStock) {
        e.identity(Product::id)
                .field(Product::id)
                .field(Product::sku)
                .fieldAlias(Product::sku, "PartNumber")
                .constraint(Product::sku, SemanticConstraint.pattern(skuPattern))
                .field(Product::name)
                .field(
                        Product::category,
                        (byte) (SemanticFieldCapabilities.FILTERABLE
                                | SemanticFieldCapabilities.SORTABLE
                                | SemanticFieldCapabilities.SELECTABLE))
                .field(
                        Product::safetyStock,
                        (byte) (SemanticFieldCapabilities.DEFAULT | SemanticFieldCapabilities.WRITABLE))
                .constraint(Product::safetyStock, SemanticConstraint.range(BigDecimal.ZERO, maxSafetyStock));
    }
}
