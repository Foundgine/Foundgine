package com.foundgine.samples.supplychain.advanced;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.samples.supplychain.advanced.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.data.SupplyChainData;
import com.foundgine.samples.supplychain.advanced.scenarios.Scenarios;

import org.junit.jupiter.api.Test;

import java.util.Set;

/**
 * <p> This was a real functional gap, not just a missing test, so it has been fixed in {@code Scenarios.java} first
 * (added an {@code Authorization.Context} parameter and a {@code supplierId} field on {@code SupplierRisk}); this
 * test now closes the coverage gap against the fixed code.
 */
class RecursiveSupplierRiskParityTest {

    private static Authorization.Context tenantAAuth() {
        return new Authorization.Context(
                "tenant-a", Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);
    }

    @Test
    void detectsTheSeedBomCycleAndTerminatesWithinTheConfiguredDepth() {
        var data = SupplyChainData.seed();

        var result = Scenarios.recursiveSupplierRisk(data, 1, 5, tenantAAuth());

        assertTrue(result.stream().anyMatch(Scenarios.SupplierRisk::cycleDetected));
        assertTrue(result.stream().allMatch(x -> x.depth() >= 0 && x.depth() <= 5));
    }

    @Test
    void doesNotReturnSupplierExposuresFromAnotherTenant() {
        var data = SupplyChainData.seed();

        var result = Scenarios.recursiveSupplierRisk(data, 1, 5, tenantAAuth());

        assertTrue(result.stream().noneMatch(x -> Integer.valueOf(3).equals(x.supplierId())));
    }
}
