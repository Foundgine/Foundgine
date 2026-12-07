package com.foundgine.core.semantic.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.semantic.RelationshipCardinality;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.metadata.EntityMetadata;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.core.semantic.metadata.SemanticModelDiscovery;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Registries that copy a subset of another catalog (the ORM-scoped registry, the older Supply Chain sample) must carry
 * the overlays with the copy, limited to the entities they hold.
 */
class FoundgineScopedOverlayTest {

    public static final class Product {
        public int getId() { return 0; }
        public String getSku() { return ""; }
    }

    public static final class Part {
        public int getId() { return 0; }
        public int getProductId() { return 0; }
    }

    public static final class Supplier {
        public int getId() { return 0; }
    }

    private static MetadataRegistry source(Consumer<FoundgineModelRegistrar> configure) {
        return new FoundgineModel() {
            @Override
            public void configure(FoundgineModelRegistrar model) {
                configure.accept(model);
            }
        }.build();
    }

    /** What FoundgineOrm and SupplyChainSemantics do: copy the named entities, then the overlays. */
    private static MetadataRegistry scoped(MetadataRegistry all, Set<String> names) {
        var out = new MetadataRegistry();
        for (EntityMetadata e : all.entities()) if (names.contains(e.name())) out.register(e);
        out.registerScopedSemanticOverlays(all);
        return out;
    }

    private static MetadataRegistry full() {
        return source(m ->
                m.identityMap(
                                Product.class,
                                e ->
                                        e.aliases("Item")
                                                .identity(Product::getId)
                                                .field(Product::getSku)
                                                .fieldAlias(Product::getSku, "PartNumber")
                                                .relationship(
                                                        "parts", EntityId.create("Part"), RelationshipCardinality.MANY)
                                                .relationship(
                                                        "supplier",
                                                        EntityId.create("Supplier"),
                                                        RelationshipCardinality.ONE))
                        .identityMap(Part.class, e -> e.aliases("Component").identity(Part::getId))
                        .identityMap(Supplier.class, e -> e.aliases("Vendor").identity(Supplier::getId)));
    }

    @Test
    void theScopedCopyCarriesTheOverlaysOfItsEntities() {
        var scoped = scoped(full(), Set.of("Product", "Part"));

        assertEquals(1, scoped.semanticOverlays().size());
        SemanticModel semantic = SemanticModelDiscovery.fromMetadata(scoped).build();
        var product = semantic.resolveEntity("Product");
        assertTrue(product.effectiveAliases().stream().anyMatch(a -> a.name().equals("Item")));
        assertTrue(semantic.resolveEntity("Part").effectiveAliases().stream().anyMatch(a -> a.name().equals("Component")));
    }

    @Test
    void theScopedContractDoesNotGrowBeyondTheCopiedEntities() {
        var scoped = scoped(full(), Set.of("Product", "Part"));

        SemanticModel semantic = SemanticModelDiscovery.fromMetadata(scoped).build();

        assertEquals(2, semantic.entities().size());
        assertFalse(semantic.findEntity("Supplier").isPresent());
        assertFalse(semantic.findEntity("Vendor").isPresent());
    }

    @Test
    void aRelationshipToAnEntityOutsideTheScopeIsLeftOut() {
        var scoped = scoped(full(), Set.of("Product", "Part"));

        var product = SemanticModelDiscovery.fromMetadata(scoped).build().resolveEntity("Product");

        assertTrue(product.relationships().stream().anyMatch(r -> r.name().equals("parts")));
        assertFalse(product.relationships().stream().anyMatch(r -> r.name().equals("supplier")));
    }

    @Test
    void aRelationshipIsKeptWhenItsTargetIsInScope() {
        var scoped = scoped(full(), Set.of("Product", "Part", "Supplier"));

        var product = SemanticModelDiscovery.fromMetadata(scoped).build().resolveEntity("Product");

        assertTrue(product.relationships().stream().anyMatch(r -> r.name().equals("supplier")));
    }

    @Test
    void aCopyWithoutTheOverlayHasADifferentContractThanOneWithIt() {
        var all = full();
        var withOverlay = scoped(all, Set.of("Product", "Part"));
        var without = new MetadataRegistry();
        for (EntityMetadata e : all.entities()) if (Set.of("Product", "Part").contains(e.name())) without.register(e);

        assertNotEquals(
                SemanticModelDiscovery.fromMetadata(without).build().contractFingerprint(),
                SemanticModelDiscovery.fromMetadata(withOverlay).build().contractFingerprint());
    }

    @Test
    void aScopeThatHoldsNoOverlaidEntityRegistersNoOverlay() {
        var all = source(m ->
                m.identityMap(Product.class, e -> e.aliases("Item").identity(Product::getId))
                        .identityMap(Supplier.class));

        assertEquals(0, scoped(all, Set.of("Supplier")).semanticOverlays().size());
    }

    @Test
    void theFullCopyFingerprintMatchesTheSource() {
        var all = full();
        var everything = scoped(all, Set.of("Product", "Part", "Supplier"));

        assertEquals(
                SemanticModelDiscovery.fromMetadata(all).build().contractFingerprint(),
                SemanticModelDiscovery.fromMetadata(everything).build().contractFingerprint());
    }
}
