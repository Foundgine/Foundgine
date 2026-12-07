package com.foundgine.samples.supplychain.advanced.manual;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.*;

import java.math.BigDecimal;

/**
 * TEST-ONLY REFERENCE. This is NOT how the sample is configured, and the running application does not use it.
 *
 * <p>The Advanced sample is configured with the fluent configuration API: {@code SupplyChainFoundgineModel} and the
 * per-entity {@code <Entity>Configuration} classes in the {@code model} package ({@code semantic(...)},
 * {@code persistence(...)}, {@code identityMap(...)}). That is the API to copy.
 *
 * <p> This class is the same small Product / ProductComponent overlay written by hand with the lower-level {@code
 * SemanticModelBuilder}. It lives in the end-to-end tests because they use it to prove that the fluent overlay and
 * the hand-authored builder produce the same semantic model. It declares only two entities, so it is not a second
 * copy of the schema.
 */
public final class ManualSupplyChainSemanticModel {
    public static final EntityId PRODUCT = EntityId.create("Product");
    public static final EntityId PRODUCT_COMPONENT = EntityId.create("ProductComponent");
    /** The Product contract the running application serves. Same as {@code build(1)}. */
    public static final SemanticModel MODEL = build();

    /** Product contract version 1. */
    public static SemanticModel build() {
        return build(1);
    }

    /**
     * Product contract of the given version (1 or 2). The structure is the same in both; the versions differ only
     * in the arguments of the Product overlay: v2 adds the {@code Goods} alias, widens the SKU pattern to 3-64
     * characters and caps {@code SafetyStock} at 100,000.
     */
    public static SemanticModel build(int version) {
        final String[] aliases;
        final String skuPattern;
        final BigDecimal maxSafetyStock;
        switch (version) {
            case 1 -> {
                aliases = new String[] {"Item", "Item2"};
                skuPattern = "^[A-Z0-9-]{3,32}$";
                maxSafetyStock = null;
            }
            case 2 -> {
                aliases = new String[] {"Item", "Item2", "Goods"};
                skuPattern = "^[A-Z0-9-]{3,64}$";
                maxSafetyStock = new BigDecimal("100000");
            }
            default -> throw new IllegalArgumentException(
                    "Supported Product contract versions are 1 and 2, got " + version + ".");
        }
        var builder = new SemanticModelBuilder();
        builder.entity(
                PRODUCT,
                "Product",
                e -> {
                    e.aliases(aliases);
                    e.identity(FieldId.create("Product", "Id"), "Id");
                    field(e, "Product", "id", int.class, SemanticFieldCapabilities.DEFAULT);
                    field(e, "Product", "sku", String.class, SemanticFieldCapabilities.DEFAULT);
                    e.fieldAlias(FieldId.create("Product", "Sku"), "PartNumber");
                    e.constraint(
                            FieldId.create("Product", "Sku"),
                            SemanticConstraint.pattern(skuPattern));
                    field(e, "Product", "name", String.class, SemanticFieldCapabilities.DEFAULT);
                    field(
                            e,
                            "Product",
                            "category",
                            String.class,
                            SemanticFieldCapabilities.DEFAULT);
                    field(
                            e,
                            "Product",
                            "safetyStock",
                            BigDecimal.class,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.constraint(
                            FieldId.create("Product", "SafetyStock"),
                            SemanticConstraint.range(BigDecimal.ZERO, maxSafetyStock));
                    e.relationship("components", PRODUCT_COMPONENT, RelationshipCardinality.MANY);
                });
        builder.entity(
                PRODUCT_COMPONENT,
                "ProductComponent",
                e -> {
                    e.identity(
                            FieldId.create("ProductComponent", "ParentProductId"),
                            "ParentProductId");
                    field(
                            e,
                            "ProductComponent",
                            "parentProductId",
                            int.class,
                            SemanticFieldCapabilities.DEFAULT);
                    field(
                            e,
                            "ProductComponent",
                            "componentProductId",
                            int.class,
                            SemanticFieldCapabilities.DEFAULT);
                    field(
                            e,
                            "ProductComponent",
                            "quantityPerParent",
                            BigDecimal.class,
                            (byte)
                                    (SemanticFieldCapabilities.DEFAULT
                                            | SemanticFieldCapabilities.WRITABLE));
                    e.constraint(
                            FieldId.create("ProductComponent", "QuantityPerParent"),
                            SemanticConstraint.range(BigDecimal.ZERO, null));
                    e.relationship("componentProduct", PRODUCT, RelationshipCardinality.ONE);
                });
        return builder.build().freeze();
    }

    private static void field(
            SemanticEntityBuilder e,
            String entity,
            String javaName,
            Class<?> type,
            byte capabilities) {
        String semantic = Character.toUpperCase(javaName.charAt(0)) + javaName.substring(1);
        e.field(FieldId.create(entity, semantic), semantic, type, null, capabilities);
    }

    public static FieldId field(String entityName, String fieldName) {
        return MODEL.get(EntityId.create(entityName)).fields().stream()
                .filter(f -> f.name().equalsIgnoreCase(fieldName))
                .findFirst()
                .orElseThrow()
                .id();
    }

    public static RelationshipId relationship(String entityName, String name) {
        return MODEL.get(EntityId.create(entityName)).relationships().stream()
                .filter(r -> r.name().equalsIgnoreCase(name))
                .findFirst()
                .orElseThrow()
                .id();
    }

    private ManualSupplyChainSemanticModel() {}
}
