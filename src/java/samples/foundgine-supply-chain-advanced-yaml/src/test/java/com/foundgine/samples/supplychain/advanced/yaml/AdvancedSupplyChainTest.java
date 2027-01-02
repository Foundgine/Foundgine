package com.foundgine.samples.supplychain.advanced.yaml;

import com.foundgine.samples.supplychain.advanced.yaml.authorization.SupplyChainAuthorization;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.runtime.authorization.ClientClaimsValidator;
import com.foundgine.samples.supplychain.advanced.yaml.data.SupplyChainData;
import com.foundgine.samples.supplychain.advanced.yaml.scenarios.Scenarios;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

public class AdvancedSupplyChainTest {
    @Test
    void seedMatchesAdvancedSecurityFixtures() {
        var d = SupplyChainData.seed();
        assertEquals(3, d.warehouses.size());
        assertEquals("tenant-b", d.warehouses.get(2).tenantId());
        assertEquals(6, d.products.size());
    }

    @Test
    void bomCycleIsDetected() {
        var auth =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);
        var cycles = Scenarios.recursiveSupplierRisk(SupplyChainData.seed(), 1, 16, auth);
        assertTrue(cycles.stream().anyMatch(Scenarios.SupplierRisk::cycleDetected));
    }

    @Test
    void tenantBWarehouseCannotBeReadByTenantA() {
        var c =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.ANALYST, false);
        assertFalse(Authorization.canReadWarehouse(c, 3));
    }

    @Test
    void claimSpoofingFailsClosed() {
        var r = ClientClaimsValidator.validate(Map.of("tenant", "tenant-a", "scope", "full"), Instant.now(),
                        SupplyChainAuthorization.clientClaimsSchema());
        assertTrue(r.isSpoofingAttempt());
        assertEquals(ClientClaimsValidator.Severity.SUSPICIOUS, r.spoofingSeverity());
        assertTrue(r.accepted().isEmpty());
    }

    @Test
    void expiryRetractsEvidence() {
        var now = Instant.parse("2026-09-11T00:00:00Z");
        var r =
                ClientClaimsValidator.validate(
                        Map.of(
                                "reason",
                                "approved operational reason",
                                "change_ticket",
                                "CHG-1234",
                                "not_after",
                                "2026-09-20T00:00:00Z"),
                        now,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertTrue(r.accepted().isEmpty());
        assertFalse(r.rejected().isEmpty());
    }

    @Test
    void warehouseClaimNarrowsExistingAuthority() {
        var identity =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.ANALYST, false);
        var r = ClientClaimsValidator.validate(Map.of("warehouse", "2"), Instant.now(),
                        SupplyChainAuthorization.clientClaimsSchema());
        var effective = Authorization.applyClaims(identity, r);
        assertEquals(Set.of(2), effective.allowedWarehouses());
    }

    @Test
    void placeOrderIsAtomicAndIdempotent() {
        var d = SupplyChainData.seed();
        var service = new com.foundgine.samples.supplychain.advanced.yaml.mutation.PlaceOrderService(d);
        var auth =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.CUSTOMER, false);
        var before =
                d.inventory.stream().filter(x -> x.id() == 900).findFirst().orElseThrow().onHand();
        var first =
                service.placeOrder(
                        "alice",
                        auth,
                        1,
                        List.of(
                                new com.foundgine.samples.supplychain.advanced.yaml.mutation
                                        .PlaceOrderService.OrderLine(4, 5)),
                        "idem-1");
        var after =
                d.inventory.stream().filter(x -> x.id() == 900).findFirst().orElseThrow().onHand();
        assertFalse(first.replay());
        assertEquals(0, before.subtract(after).compareTo(BigDecimal.valueOf(5)));
        assertEquals(1, d.orders.size());
        var replay =
                service.placeOrder(
                        "alice",
                        auth,
                        1,
                        List.of(
                                new com.foundgine.samples.supplychain.advanced.yaml.mutation
                                        .PlaceOrderService.OrderLine(4, 5)),
                        "idem-1");
        assertTrue(replay.replay());
        assertEquals(first.orderId(), replay.orderId());
        assertEquals(1, d.orders.size());
        assertEquals(
                after,
                d.inventory.stream().filter(x -> x.id() == 900).findFirst().orElseThrow().onHand());
    }

    @Test
    void placeOrderFailsClosedForRestrictedWarehouse() {
        var d = SupplyChainData.seed();
        var service = new com.foundgine.samples.supplychain.advanced.yaml.mutation.PlaceOrderService(d);
        var auth =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.CUSTOMER, false);
        assertThrows(
                IllegalStateException.class,
                () ->
                        service.placeOrder(
                                "alice",
                                auth,
                                1,
                                List.of(
                                        new com.foundgine.samples.supplychain.advanced.yaml.mutation
                                                .PlaceOrderService.OrderLine(4, 5000)),
                                "idem-restricted"));
        assertTrue(d.orders.isEmpty());
        assertTrue(d.idempotency.isEmpty());
    }

    @Test
    void placeOrderRejectsReadOnlyClaims() {
        var d = SupplyChainData.seed();
        var service = new com.foundgine.samples.supplychain.advanced.yaml.mutation.PlaceOrderService(d);
        var auth =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.CUSTOMER, true);
        assertThrows(
                SecurityException.class,
                () ->
                        service.placeOrder(
                                "alice",
                                auth,
                                1,
                                List.of(
                                        new com.foundgine.samples.supplychain.advanced.yaml.mutation
                                                .PlaceOrderService.OrderLine(4, 1)),
                                "idem-readonly"));
    }
}
