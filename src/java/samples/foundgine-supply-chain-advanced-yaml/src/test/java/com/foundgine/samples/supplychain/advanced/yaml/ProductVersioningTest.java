package com.foundgine.samples.supplychain.advanced.yaml;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.semantic.SemanticConstraintKind;
import com.foundgine.core.semantic.SemanticEntity;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.runtime.FoundgineOptions;
import com.foundgine.runtime.controlplane.auditlog.InMemoryAuditLog;
import com.foundgine.samples.supplychain.advanced.yaml.data.SupplyChainData;
import com.foundgine.samples.supplychain.advanced.yaml.intent.SupplyChainIntentService;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.AdvancedMcpFacade;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/**
 * Two versions of the Product contract, each its own built model: the structure is shared and the per-version
 * overlay differs only in its arguments, so the delta is visible and the fingerprints differ. Mirrors the C#
 * {@code ProductVersioningTests}.
 */
class ProductVersioningTest {
    private static SemanticEntity product(int version) {
        var model = SupplyChainSemanticModel.build(version);
        return model.get(SupplyChainSemanticModel.PRODUCT);
    }

    private static BigDecimal safetyStockMaximum(SemanticEntity product) {
        return product.fields().stream()
                .filter(f -> f.name().equals("SafetyStock"))
                .findFirst()
                .orElseThrow()
                .effectiveConstraints().stream()
                .filter(c -> c.kind() == SemanticConstraintKind.RANGE)
                .findFirst()
                .orElseThrow()
                .maximum();
    }

    @Test
    void v2AddsAnAliasAndASafetyStockBoundWithoutChangingTheStructure() {
        var v1 = product(1);
        var v2 = product(2);

        assertTrue(v1.effectiveAliases().stream().noneMatch(a -> a.name().equalsIgnoreCase("Goods")));
        assertTrue(v2.effectiveAliases().stream().anyMatch(a -> a.name().equalsIgnoreCase("Goods")));
        assertEquals(v1.fields().size(), v2.fields().size());
        assertNull(safetyStockMaximum(v1));
        assertEquals(0, new BigDecimal("100000").compareTo(safetyStockMaximum(v2)));
    }

    @Test
    void v2WidensTheSkuPattern() {
        String v1 = skuPattern(product(1));
        String v2 = skuPattern(product(2));

        assertEquals("^[A-Z0-9-]{3,32}$", v1);
        assertEquals("^[A-Z0-9-]{3,64}$", v2);
    }

    private static String skuPattern(SemanticEntity product) {
        return product.fields().stream()
                .filter(f -> f.name().equals("Sku"))
                .findFirst()
                .orElseThrow()
                .effectiveConstraints().stream()
                .filter(c -> c.kind() == SemanticConstraintKind.PATTERN)
                .findFirst()
                .orElseThrow()
                .value();
    }

    @Test
    void anUnsupportedVersionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> SupplyChainSemanticModel.build(3));
        assertThrows(IllegalArgumentException.class, () -> SupplyChainSemanticModel.build(0));
    }

    @Test
    void eachVersionHasItsOwnStableContractFingerprint() {
        var v1 = SupplyChainSemanticModel.build(1).contractFingerprint();
        var v2 = SupplyChainSemanticModel.build(2).contractFingerprint();

        assertNotEquals(v1, v2);
        assertEquals(v1, SupplyChainSemanticModel.build(1).contractFingerprint());
        assertEquals(v2, SupplyChainSemanticModel.build(2).contractFingerprint());
    }

    @Test
    void theModelTheApplicationServesTodayIsVersionOne() {
        assertEquals(
                SupplyChainSemanticModel.build(1).contractFingerprint(),
                SupplyChainSemanticModel.MODEL.contractFingerprint());
    }

    @Test
    void bothVersionsRegisterUnderTheirOwnLabels() {
        var options = new FoundgineOptions()
                .addModel("v1", SupplyChainSemanticModel.build(1), true)
                .addModel("v2", SupplyChainSemanticModel.build(2));

        var catalog = options.buildModelCatalog();

        assertEquals("v1", catalog.defaultLabel());
        assertTrue(catalog.labels().containsAll(java.util.List.of("v1", "v2")));
        assertEquals(
                SupplyChainSemanticModel.build(2).contractFingerprint(),
                catalog.get("v2").model().contractFingerprint());
    }

    @Test
    void theIntentServiceServesTheRequestedVersion() {
        var data = SupplyChainData.seed();
        var v1 = new SupplyChainIntentService(data);
        var v1Explicit = new SupplyChainIntentService(data, new InMemoryAuditLog(), 1);
        var v2 = new SupplyChainIntentService(data, new InMemoryAuditLog(), 2);

        assertEquals(SupplyChainSemanticModel.build(1).contractFingerprint(), v1.contractFingerprint());
        assertEquals(v1.contractFingerprint(), v1Explicit.contractFingerprint());
        assertEquals(SupplyChainSemanticModel.build(2).contractFingerprint(), v2.contractFingerprint());
        assertNotEquals(v1.contractFingerprint(), v2.contractFingerprint());
        assertThrows(IllegalArgumentException.class,
                () -> new SupplyChainIntentService(data, new InMemoryAuditLog(), 3));
    }

    @Test
    void theMcpFacadeAcceptsAVersionAndRejectsUnsupportedOnes() {
        var auth = new Authorization.Context(
                "tenant-a", java.util.Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);

        assertNotNull(new AdvancedMcpFacade(SupplyChainData.seed(), auth));
        assertNotNull(new AdvancedMcpFacade(SupplyChainData.seed(), auth, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new AdvancedMcpFacade(SupplyChainData.seed(), auth, 3));
    }
}
