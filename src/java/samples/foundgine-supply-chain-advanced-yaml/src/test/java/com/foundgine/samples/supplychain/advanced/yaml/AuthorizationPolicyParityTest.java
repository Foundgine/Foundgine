package com.foundgine.samples.supplychain.advanced.yaml;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationOperationName;
import com.foundgine.core.abstractions.AuthorizationPredicateKind;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.SupplyChainAuthorization;
import com.foundgine.runtime.authorization.ClientClaimsValidator;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

/** Content-level parity with the C# AuthorizationPolicyTests. */
class AuthorizationPolicyParityTest {
    private static final Instant NOW = Instant.parse("2026-08-28T00:00:00Z");

    @Test
    void entityFieldRelationshipConditionalWriteAndNamedOperationPoliciesAreDistinct() {
        var analyst =
                SupplyChainAuthorization.create("tenant-a", SupplyChainAuthorization.Role.ANALYST);
        var operator =
                SupplyChainAuthorization.create(
                        "tenant-a", SupplyChainAuthorization.Role.WAREHOUSE_OPERATOR);

        assertTrue(
                analyst.canAccessEntity(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.PRODUCT));
        assertTrue(
                analyst.canAccessEntity(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.COMPLIANCE_INCIDENT));
        assertFalse(
                analyst.canAccessField(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.INVENTORY_LOT,
                        SupplyChainAuthorization.field("InventoryLot", "Quarantined")));
        assertFalse(
                operator.canAccessRelationship(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.SUPPLIER,
                        SupplyChainAuthorization.relationship("Supplier", "incidents")));
        assertNotNull(
                analyst.getPredicate(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.WAREHOUSE,
                        AuthorizationOperation.READ));
        assertFalse(
                analyst.getEntityAccess(
                                com.foundgine.samples.supplychain.advanced.yaml.semantics
                                        .SupplyChainSemanticModel.INVENTORY_LOT,
                                AuthorizationOperation.WRITE)
                        .isAllowed());
        assertFalse(
                operator.getEntityAccess(
                                com.foundgine.samples.supplychain.advanced.yaml.semantics
                                        .SupplyChainSemanticModel.INVENTORY_LOT,
                                AuthorizationOperation.WRITE,
                                new AuthorizationOperationName("inventory.reconcile"))
                        .isAllowed());
        assertTrue(
                operator.getEntityAccess(
                                com.foundgine.samples.supplychain.advanced.yaml.semantics
                                        .SupplyChainSemanticModel.INVENTORY_LOT,
                                AuthorizationOperation.WRITE)
                        .isAllowed());
    }

    @Test
    void identityClaimsAreNeverAcceptedAndFailClosed() {
        for (String key :
                new String[] {"role", "tenant", "tenantId", "actor", "isAdmin", "permissions"}) {
            var result = ClientClaimsValidator.validate(Map.of(key, "SupplyChainManager"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
            assertTrue(result.isSpoofingAttempt(), key);
            assertTrue(result.accepted().isEmpty(), key);
            assertTrue(
                    result.rejected().stream().anyMatch(x -> x.key().equalsIgnoreCase(key)), key);
        }
    }

    @Test
    void identityClaimIsRejectedEvenWhenValueMatches() {
        var result = ClientClaimsValidator.validate(Map.of("tenant", "tenant-a"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertTrue(result.isSpoofingAttempt());
    }

    @Test
    void unrecognizedClaimsAreDroppedIndividually() {
        var result = ClientClaimsValidator.validate(Map.of("favorite_color", "blue", "scope", "read-only"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertFalse(result.isSpoofingAttempt());
        assertEquals("read-only", result.accepted().get("scope"));
        assertTrue(result.rejected().stream().anyMatch(x -> x.key().equals("favorite_color")));
    }

    @Test
    void malformedClaimsAreRejectedIndividually() {
        for (var entry :
                Map.of(
                                "scope", "full-access",
                                "warehouse", "-3",
                                "max_rows", "999999",
                                "reason", "short",
                                "change_ticket", "TICKET-1",
                                "not_after", "not-a-date")
                        .entrySet()) {
            var result = ClientClaimsValidator.validate(Map.of(entry.getKey(), entry.getValue()), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
            assertFalse(result.isSpoofingAttempt(), entry.getKey());
            assertFalse(result.accepted().containsKey(entry.getKey()), entry.getKey());
            assertTrue(
                    result.rejected().stream().anyMatch(x -> x.key().equals(entry.getKey())),
                    entry.getKey());
        }
        for (var entry :
                Map.of(
                                "warehouse",
                                "999999999999999999999999",
                                "max_rows",
                                "999999999999999999999999")
                        .entrySet()) {
            var result = ClientClaimsValidator.validate(Map.of(entry.getKey(), entry.getValue()), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
            assertFalse(result.isSpoofingAttempt(), entry.getKey());
            assertFalse(result.accepted().containsKey(entry.getKey()), entry.getKey());
            assertTrue(
                    result.rejected().stream().anyMatch(x -> x.key().equals(entry.getKey())),
                    entry.getKey());
        }
    }

    @Test
    void expiredEvidenceIsRetracted() {
        var result =
                ClientClaimsValidator.validate(
                        Map.of(
                                "reason", "Quarterly cycle count discrepancy",
                                "change_ticket", "CHG-4821",
                                "not_after", "2020-01-01T00:00:00Z"),
                        NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertFalse(result.isSpoofingAttempt());
        assertFalse(result.accepted().containsKey("reason"));
        assertFalse(result.accepted().containsKey("change_ticket"));
        assertFalse(result.accepted().containsKey("not_after"));
    }

    @Test
    void wellFormedEvidenceWithoutExpiryIsAccepted() {
        var result =
                ClientClaimsValidator.validate(
                        Map.of(
                                "reason", "Quarterly cycle count discrepancy",
                                "change_ticket", "CHG-4821"),
                        NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertFalse(result.isSpoofingAttempt());
        assertEquals("CHG-4821", result.accepted().get("change_ticket"));
        assertTrue(result.rejected().isEmpty());
    }

    @Test
    void readOnlyClaimNarrowsManagerWriteAccess() {
        var validated = ClientClaimsValidator.validate(Map.of("scope", "read-only"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        var manager =
                SupplyChainAuthorization.create(
                        "tenant-a",
                        SupplyChainAuthorization.Role.SUPPLY_CHAIN_MANAGER,
                        validated.accepted());
        var unrestricted =
                SupplyChainAuthorization.create(
                        "tenant-a", SupplyChainAuthorization.Role.SUPPLY_CHAIN_MANAGER);
        assertFalse(
                manager.canWriteEntity(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.INVENTORY_LOT));
        assertTrue(
                unrestricted.canWriteEntity(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.INVENTORY_LOT));
    }

    @Test
    void warehouseScopeIsAndedWithTenantPredicateOnWarehouse() {
        var validated = ClientClaimsValidator.validate(Map.of("warehouse", "12"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        var policy =
                SupplyChainAuthorization.create(
                        "tenant-a", SupplyChainAuthorization.Role.ANALYST, validated.accepted());
        var predicate =
                policy.getPredicate(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.WAREHOUSE,
                        AuthorizationOperation.READ);
        assertNotNull(predicate);
        assertEquals(AuthorizationPredicateKind.AND, predicate.kind());
    }

    @Test
    void warehouseScopeAloneConstrainsInventoryLotWithoutInventedTenantPredicate() {
        var policy =
                SupplyChainAuthorization.create(
                        "tenant-a",
                        SupplyChainAuthorization.Role.ANALYST,
                        Map.of("warehouse", "12"));
        var predicate =
                policy.getPredicate(
                        com.foundgine.samples.supplychain.advanced.yaml.semantics
                                .SupplyChainSemanticModel.INVENTORY_LOT,
                        AuthorizationOperation.READ);
        assertNotNull(predicate);
        assertEquals(AuthorizationPredicateKind.EQUAL, predicate.kind());
    }

    @Test
    void commandEntityGrantsAreDeclaredSeparatelyFromPersistedDomainEntities() {
        var customer = SupplyChainAuthorization.create("tenant-a", SupplyChainAuthorization.Role.CUSTOMER);
        var manager = SupplyChainAuthorization.create("tenant-a", SupplyChainAuthorization.Role.SUPPLY_CHAIN_MANAGER);
        var operator = SupplyChainAuthorization.create("tenant-a", SupplyChainAuthorization.Role.WAREHOUSE_OPERATOR);
        var placeOrder = com.foundgine.core.abstractions.EntityId.create("PlaceOrderCommand");
        var cancelOrder = com.foundgine.core.abstractions.EntityId.create("CancelOrderCommand");
        assertTrue(customer.canWriteEntity(placeOrder));
        assertTrue(customer.canWriteEntity(cancelOrder));
        assertTrue(customer.canWriteField(placeOrder,
                com.foundgine.core.abstractions.FieldId.create("PlaceOrderCommand", "CustomerId")));
        assertTrue(customer.canAccessField(placeOrder,
                com.foundgine.core.abstractions.FieldId.create("PlaceOrderCommand", "OrderId")));
        assertFalse(customer.canAccessField(placeOrder,
                com.foundgine.core.abstractions.FieldId.create("PlaceOrderCommand", "Actor")));
        assertTrue(manager.canWriteEntity(placeOrder));
        assertTrue(manager.canWriteEntity(cancelOrder));
        assertFalse(operator.canWriteEntity(placeOrder));
        assertFalse(operator.canWriteEntity(cancelOrder));
        assertTrue(FoundgineAuthorization.buildAuthorization(new com.foundgine.samples.supplychain.advanced.yaml.authorization.CommandAuthorizationModel()).rootRoles("PlaceOrderCommand").isEmpty());

        var readOnly = SupplyChainAuthorization.create(
                "tenant-a", SupplyChainAuthorization.Role.CUSTOMER, Map.of("scope", "read-only"));
        assertFalse(readOnly.canWriteEntity(placeOrder));
    }

    @Test
    void multiWarehouseClaimIsValidatedAndCompiledAsAnOrAllowList() {
        var validated = ClientClaimsValidator.validate(Map.of("warehouse", "12,13"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertFalse(validated.isSpoofingAttempt());
        assertArrayEquals(new int[] {12, 13}, (int[]) validated.typedAccepted().get("warehouse"));
        var policy = SupplyChainAuthorization.create(
                "tenant-a", SupplyChainAuthorization.Role.ANALYST, validated.accepted());
        var predicate = policy.getPredicate(
                com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.WAREHOUSE,
                AuthorizationOperation.READ);
        assertNotNull(predicate);
        assertEquals(AuthorizationPredicateKind.AND, predicate.kind());
        assertEquals(AuthorizationPredicateKind.OR, predicate.right().kind());

        var malformed = ClientClaimsValidator.validate(Map.of("warehouse", "12,not-an-id"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        assertFalse(malformed.isSpoofingAttempt());
        assertFalse(malformed.accepted().containsKey("warehouse"));
    }

    @Test
    void validatedMultiWarehouseClaimNarrowsTheTrustedActorAllowList() {
        var identity = new com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization.Context(
                "tenant-a", java.util.Set.of(10, 12, 13),
                com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization.Role.ANALYST, false);
        var validated = ClientClaimsValidator.validate(Map.of("warehouse", "12,13"), NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        var scoped = com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization.applyClaims(identity, validated);
        assertEquals(java.util.Set.of(12, 13), scoped.allowedWarehouses());
    }

    @Test
    void managerRelationshipWriteIsDeclaredAndOperatorRelationshipWriteIsDenied() {
        var manager = SupplyChainAuthorization.create(
                "tenant-a", SupplyChainAuthorization.Role.SUPPLY_CHAIN_MANAGER);
        var operator = SupplyChainAuthorization.create(
                "tenant-a", SupplyChainAuthorization.Role.WAREHOUSE_OPERATOR);
        var warehouse = com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel.WAREHOUSE;
        var inventory = SupplyChainAuthorization.relationship("Warehouse", "inventory");
        assertTrue(manager.canWriteRelationship(warehouse, inventory));
        assertFalse(operator.canWriteRelationship(warehouse, inventory));
    }

    @Test
    void reconcileRequiresManagerAndValidEvidence() {
        var model =
                com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel
                        .INVENTORY_LOT;
        var noEvidence =
                SupplyChainAuthorization.create(
                        "tenant-a", SupplyChainAuthorization.Role.SUPPLY_CHAIN_MANAGER);
        assertFalse(
                noEvidence
                        .getEntityAccess(
                                model,
                                AuthorizationOperation.WRITE,
                                new AuthorizationOperationName("inventory.reconcile"))
                        .isAllowed());

        var evidence =
                ClientClaimsValidator.validate(
                        Map.of(
                                "reason",
                                "Quarterly cycle count discrepancy",
                                "change_ticket",
                                "CHG-4821"),
                        NOW,
                        SupplyChainAuthorization.clientClaimsSchema());
        var manager =
                SupplyChainAuthorization.create(
                        "tenant-a",
                        SupplyChainAuthorization.Role.SUPPLY_CHAIN_MANAGER,
                        evidence.accepted());
        assertTrue(
                manager.getEntityAccess(
                                model,
                                AuthorizationOperation.WRITE,
                                new AuthorizationOperationName("inventory.reconcile"))
                        .isAllowed());

        var operator =
                SupplyChainAuthorization.create(
                        "tenant-a",
                        SupplyChainAuthorization.Role.WAREHOUSE_OPERATOR,
                        evidence.accepted());
        assertFalse(
                operator.getEntityAccess(
                                model,
                                AuthorizationOperation.WRITE,
                                new AuthorizationOperationName("inventory.reconcile"))
                        .isAllowed());
    }
}
