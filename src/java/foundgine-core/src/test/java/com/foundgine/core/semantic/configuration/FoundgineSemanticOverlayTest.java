package com.foundgine.core.semantic.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.RelationshipCardinality;
import com.foundgine.core.semantic.SemanticConstraint;
import com.foundgine.core.semantic.SemanticConstraintKind;
import com.foundgine.core.semantic.SemanticEntity;
import com.foundgine.core.semantic.SemanticField;
import com.foundgine.core.semantic.SemanticFieldCapabilities;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * The hand-authored semantic overlay can be declared inside the fluent model chain ({@code identityMap(T, body)} /
 * {@code semanticOverlay}) and travels with the metadata, so {@code fromMetadata} applies it without a second step.
 * Mirrors the C# {@code FluentSemanticOverlayTests}.
 */
class FoundgineSemanticOverlayTest {

    public static final class Product {
        public int getId() { return 0; }
        public String getSku() { return ""; }
        public BigDecimal getSafetyStock() { return BigDecimal.ZERO; }
        public List<Part> getParts() { return List.of(); }
    }

    public static final class Part {
        public int getId() { return 0; }
        public int getProductId() { return 0; }
    }

    public static final class Plain {
        public int getId() { return 0; }
    }

    private static FoundgineModel model(Consumer<FoundgineModelRegistrar> configure) {
        return new FoundgineModel() {
            @Override
            public void configure(FoundgineModelRegistrar model) {
                configure.accept(model);
            }
        };
    }

    private static SemanticEntity entity(SemanticModel model, String name) {
        return model.entities().stream()
                .filter(e -> e.name().equalsIgnoreCase(name))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no entity " + name));
    }

    private static SemanticField field(SemanticEntity entity, String name) {
        return entity.fields().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void identityMapWithABodyOverlaysAliasesAndConstraintsOntoTheDiscoveredModel() {
        MetadataRegistry registry =
                model(m ->
                                m.identityMap(
                                        Product.class,
                                        e ->
                                                e.aliases("Item", "Item2")
                                                        .identity(Product::getId)
                                                        .field(Product::getSku)
                                                        .fieldAlias(Product::getSku, "PartNumber")
                                                        .constraint(
                                                                Product::getSku,
                                                                SemanticConstraint.pattern("^[A-Z0-9-]{3,32}$"))
                                                        .field(
                                                                Product::getSafetyStock,
                                                                (byte) (SemanticFieldCapabilities.DEFAULT
                                                                        | SemanticFieldCapabilities.WRITABLE))
                                                        .constraint(
                                                                Product::getSafetyStock,
                                                                SemanticConstraint.range(BigDecimal.ZERO, null))))
                        .build();

        SemanticEntity product = entity(SemanticModelDiscovery.fromMetadata(registry).build(), "Product");

        assertTrue(product.effectiveAliases().stream().anyMatch(a -> a.name().equals("Item")));
        assertTrue(product.effectiveAliases().stream().anyMatch(a -> a.name().equals("Item2")));
        SemanticField sku = field(product, "sku");
        assertTrue(sku.effectiveAliases().stream().anyMatch(a -> a.name().equals("PartNumber")));
        assertTrue(sku.effectiveConstraints().stream().anyMatch(c -> c.kind() == SemanticConstraintKind.PATTERN));
        SemanticField stock = field(product, "safetyStock");
        assertTrue((stock.capabilities() & SemanticFieldCapabilities.WRITABLE) != 0);
        assertTrue(stock.effectiveConstraints().stream().anyMatch(c -> c.kind() == SemanticConstraintKind.RANGE));
    }

    @Test
    void theOverlayKeepsTheStructuralIdentityOfTheDiscoveredEntity() {
        MetadataRegistry registry =
                model(m -> m.identityMap(Product.class, e -> e.identity(Product::getId).field(Product::getSku)))
                        .build();

        SemanticModel discovered = SemanticModelDiscovery.discover(registry);
        SemanticModel merged = SemanticModelDiscovery.fromMetadata(registry).build();

        assertEquals(entity(discovered, "Product").id(), entity(merged, "Product").id());
        assertEquals(
                field(entity(discovered, "Product"), "sku").id(),
                field(entity(merged, "Product"), "sku").id());
    }

    @Test
    void entityNameFollowsToEntityDeclaredAnywhereInTheModel() {
        MetadataRegistry registry =
                model(m ->
                                m.semanticOverlay(Product.class, e -> e.aliases("Goods").identity(Product::getId))
                                        .semantic(Product.class, s -> s.toEntity("Item"))
                                        .identityMap(Product.class))
                        .build();

        SemanticModel semantic = SemanticModelDiscovery.fromMetadata(registry).build();

        assertFalse(semantic.entities().stream().anyMatch(e -> e.name().equals("Product")));
        assertTrue(entity(semantic, "Item").effectiveAliases().stream().anyMatch(a -> a.name().equals("Goods")));
    }

    @Test
    void anExplicitEntityNameWins() {
        MetadataRegistry registry =
                model(m ->
                                m.semantic(Product.class, s -> s.toEntity("Item"))
                                        .identityMap(
                                                Product.class,
                                                e -> e.aliases("Goods").identity(Product::getId),
                                                "Item"))
                        .build();

        assertTrue(
                entity(SemanticModelDiscovery.fromMetadata(registry).build(), "Item").effectiveAliases().stream()
                        .anyMatch(a -> a.name().equals("Goods")));
    }

    @Test
    void relationshipsBetweenOverlaidEntitiesAreTypedAndUseDerivedIds() {
        MetadataRegistry registry =
                model(m ->
                                m.identityMap(
                                                Product.class,
                                                e ->
                                                        e.identity(Product::getId)
                                                                .relationship(
                                                                        "parts",
                                                                        EntityId.create("Part"),
                                                                        RelationshipCardinality.MANY))
                                        .identityMap(Part.class, e -> e.identity(Part::getId)))
                        .build();

        SemanticModel semantic = SemanticModelDiscovery.fromMetadata(registry).build();

        var parts = entity(semantic, "Product").relationships().stream()
                .filter(r -> r.name().equals("parts"))
                .findFirst()
                .orElseThrow();
        assertEquals(entity(semantic, "Part").id(), parts.target());
        assertEquals(RelationshipCardinality.MANY, parts.cardinality());
    }

    @Test
    void aBodyForSeveralEntitiesCanBeDeclaredAtOnce() {
        MetadataRegistry registry =
                model(m ->
                                m.identityMap(Product.class)
                                        .identityMap(Part.class)
                                        .semanticOverlay(
                                                overlay ->
                                                        overlay.entity(
                                                                        EntityId.create("Product"),
                                                                        "Product",
                                                                        e -> e.aliases("Item").identity("id"))
                                                                .entity(
                                                                        EntityId.create("Part"),
                                                                        "Part",
                                                                        e -> e.aliases("Component").identity("id"))))
                        .build();

        SemanticModel semantic = SemanticModelDiscovery.fromMetadata(registry).build();

        assertTrue(entity(semantic, "Product").effectiveAliases().stream().anyMatch(a -> a.name().equals("Item")));
        assertTrue(entity(semantic, "Part").effectiveAliases().stream().anyMatch(a -> a.name().equals("Component")));
    }

    @Test
    void declaringTheOverlayOfOneEntityTwiceIsRejectedWithAClearMessage() {
        FoundgineModel model =
                model(m ->
                        m.identityMap(Product.class, e -> e.identity(Product::getId))
                                .semanticOverlay(Product.class, e -> e.identity(Product::getId)));

        IllegalStateException error = assertThrows(IllegalStateException.class, model::build);

        assertTrue(error.getMessage().contains("'Product'"));
        assertTrue(error.getMessage().contains("more than once"));
    }

    @Test
    void aModelWithoutOverlaysIsUnchangedAndCarriesNone() {
        MetadataRegistry registry = model(m -> m.identityMap(Plain.class)).build();

        assertTrue(registry.semanticOverlays().isEmpty());
        assertTrue(
                entity(SemanticModelDiscovery.fromMetadata(registry).build(), "Plain").effectiveAliases().isEmpty());
    }

    @Test
    void buildIntoCarriesTheOverlayIntoAnExistingRegistry() {
        MetadataRegistry existing = new MetadataRegistry();
        model(m -> m.identityMap(Product.class, e -> e.aliases("Item").identity(Product::getId))).buildInto(existing);

        assertEquals(1, existing.semanticOverlays().size());
        assertTrue(
                entity(SemanticModelDiscovery.fromMetadata(existing).build(), "Product").effectiveAliases().stream()
                        .anyMatch(a -> a.name().equals("Item")));
    }

    @Test
    void theOverlayIsPartOfTheContractFingerprint() {
        SemanticModel without =
                SemanticModelDiscovery.fromMetadata(model(m -> m.identityMap(Product.class)).build()).build();
        SemanticModel with =
                SemanticModelDiscovery.fromMetadata(
                                model(m -> m.identityMap(Product.class, e -> e.aliases("Item").identity(Product::getId)))
                                        .build())
                        .build();

        assertNotEquals(
                without.freeze().createSnapshot().contractFingerprint(),
                with.freeze().createSnapshot().contractFingerprint());
    }

    @Test
    void overlayFieldIdsFollowTheModelsFieldNaming() {
        MetadataRegistry registry =
                model(m ->
                                m.semantic(Product.class, s -> s.hasFieldNaming(FieldNaming.PASCAL_CASE))
                                        .identityMap(
                                                Product.class,
                                                e ->
                                                        e.identity(Product::getId)
                                                                .field(Product::getSku)
                                                                .fieldAlias(Product::getSku, "PartNumber")))
                        .build();

        SemanticModel discovered = SemanticModelDiscovery.discover(registry);
        SemanticEntity merged = entity(SemanticModelDiscovery.fromMetadata(registry).build(), "Product");

        assertEquals(field(entity(discovered, "Product"), "Sku").id(), field(merged, "Sku").id());
        assertTrue(field(merged, "Sku").effectiveAliases().stream().anyMatch(a -> a.name().equals("PartNumber")));
        assertEquals(entity(discovered, "Product").fields().size(), merged.fields().size());
    }

    @Test
    void aKeySelectorRelationshipDeclaresTheSameRelationshipAsTheNameTargetForm() {
        MetadataRegistry keyed =
                model(m ->
                                m.identityMap(
                                                Product.class,
                                                e ->
                                                        e.identity(Product::getId)
                                                                .relationship(
                                                                        "parts",
                                                                        Product::getId,
                                                                        Part::getProductId,
                                                                        EntityId.create("Part"),
                                                                        RelationshipCardinality.MANY))
                                        .identityMap(Part.class, e -> e.identity(Part::getId)))
                        .build();
        MetadataRegistry plain =
                model(m ->
                                m.identityMap(
                                                Product.class,
                                                e ->
                                                        e.identity(Product::getId)
                                                                .relationship(
                                                                        "parts",
                                                                        EntityId.create("Part"),
                                                                        RelationshipCardinality.MANY))
                                        .identityMap(Part.class, e -> e.identity(Part::getId)))
                        .build();

        assertEquals(
                SemanticModelDiscovery.fromMetadata(plain).build().contractFingerprint(),
                SemanticModelDiscovery.fromMetadata(keyed).build().contractFingerprint());
    }

    @Test
    void aKeySelectorRelationshipWithKeysOfDifferentTypesIsRejectedWithBothKeyNames() {
        FoundgineModel model =
                model(m ->
                        m.identityMap(
                                        Product.class,
                                        e ->
                                                e.identity(Product::getId)
                                                        .relationship(
                                                                "parts",
                                                                Product::getSku,
                                                                Part::getProductId,
                                                                EntityId.create("Part"),
                                                                RelationshipCardinality.MANY))
                                .identityMap(Part.class, e -> e.identity(Part::getId)));

        IllegalStateException error = assertThrows(IllegalStateException.class, model::build);

        assertTrue(error.getMessage().contains("'Product.parts'"));
        assertTrue(error.getMessage().contains("'sku' (String)"));
        assertTrue(error.getMessage().contains("'productId' (Integer)"));
    }
}
