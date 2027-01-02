package com.foundgine.samples.supplychain.advanced.yaml;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationOperationName;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.SupplyChainAuthorization;
import com.foundgine.samples.supplychain.advanced.yaml.model.SupplyChainFoundgineModel;
import com.foundgine.samples.supplychain.advanced.yaml.jpa.AdvancedJpaPolicy;
import com.foundgine.samples.supplychain.advanced.yaml.semantics.SupplyChainSemanticModel;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class YamlAuthorizationDeclarationTest {
    @Test
    void yamlGeneratedAuthorizationIsTheModelRegistrationSource() {
        var declaration = FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());

        assertTrue(declaration.roles().containsAll(Set.of(
                "CUSTOMER", "ANALYST", "WAREHOUSE_OPERATOR", "SUPPLY_CHAIN_MANAGER")));
        assertTrue(declaration.readableEntities("ANALYST").contains("ComplianceIncident"));
        assertTrue(declaration.readableEntities("CUSTOMER").contains("Product"));
        assertTrue(declaration.readableEntities("CUSTOMER").stream().noneMatch("Supplier"::equals));
        assertTrue(declaration.readableEntities("WAREHOUSE_OPERATOR").contains("InventoryLot"));
    }

    @Test
    void advancedModelCompilesRoleRowFieldAndCapabilityDeclarations() {
        var authorization = FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());

        assertTrue(authorization.roles().containsAll(Set.of(
                "CUSTOMER", "ANALYST", "WAREHOUSE_OPERATOR", "SUPPLY_CHAIN_MANAGER")));
        assertTrue(authorization.readableEntities("ANALYST").contains("ComplianceIncident"));
        assertTrue(authorization.readableEntities("CUSTOMER").contains("Product"));
        assertTrue(authorization.readableEntities("CUSTOMER").stream().noneMatch("Supplier"::equals));
    }

    @Test
    void runtimeAdapterPreservesFluentEntityAndFieldDecisionsForEveryRole() {
        var declaration = FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());
        for (var role : SupplyChainAuthorization.Role.values()) {
            var identity = new AuthorizationIdentity(true, Set.of(role.name()), Map.of("tenant_id", "tenant-a"));
            var fluent = declaration.createPolicy(() -> identity);
            var adapter = SupplyChainAuthorization.create("tenant-a", role);
            for (var entity : SupplyChainSemanticModel.MODEL.entities()) {
                assertEquals(adapter.canAccessEntity(entity.id()), fluent.canAccessEntity(entity.id()),
                        "entity " + entity.name() + " for " + role);
                if (!fluent.canAccessEntity(entity.id())) continue;
                for (var field : entity.fields()) {
                    assertEquals(adapter.canAccessField(entity.id(), field.id()), fluent.canAccessField(entity.id(), field.id()),
                            "field " + entity.name() + "." + field.name() + " for " + role);
                }
                for (var relationship : entity.relationships()) {
                    assertEquals(adapter.canAccessRelationship(entity.id(), relationship.id()),
                            fluent.canAccessRelationship(entity.id(), relationship.id()),
                            "relationship " + entity.name() + "." + relationship.name() + " for " + role);
                }
            }
        }
    }

    @Test
    void fluentTenantPredicatesArePresentAndFailClosedWhenTheClaimIsMissing() {
        var declaration = FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());
        var missingClaim = new AuthorizationIdentity(true, Set.of("ANALYST"), Map.of());
        var missingPolicy = declaration.createPolicy(() -> missingClaim);
        assertNotNull(missingPolicy.getPredicate(SupplyChainSemanticModel.WAREHOUSE, AuthorizationOperation.READ));
        assertNotNull(missingPolicy.getPredicate(SupplyChainSemanticModel.SUPPLIER, AuthorizationOperation.READ));

        var valid = new AuthorizationIdentity(true, Set.of("ANALYST"), Map.of("tenant_id", "tenant-a"));
        var validPolicy = declaration.createPolicy(() -> valid);
        assertNotNull(validPolicy.getPredicate(SupplyChainSemanticModel.WAREHOUSE, AuthorizationOperation.READ));
        assertNull(validPolicy.getPredicate(SupplyChainSemanticModel.PRODUCT, AuthorizationOperation.READ));
    }

    @Test
    void namedReconciliationCapabilityRequiresBothEvidenceClaims() {
        var declaration = FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());
        var withoutEvidence = new AuthorizationIdentity(true, Set.of("SUPPLY_CHAIN_MANAGER"), Map.of("tenant_id", "tenant-a"));
        var denied = declaration.createPolicy(() -> withoutEvidence).getEntityAccess(
                SupplyChainSemanticModel.INVENTORY_LOT, AuthorizationOperation.WRITE,
                new AuthorizationOperationName("inventory.reconcile"));
        assertEquals(com.foundgine.core.abstractions.AuthorizationDecision.DENIED, denied);

        var withEvidence = new AuthorizationIdentity(true, Set.of("SUPPLY_CHAIN_MANAGER"),
                Map.of("tenant_id", "tenant-a", "reason", "cycle-count", "change_ticket", "CHG-0042"));
        var allowed = declaration.createPolicy(() -> withEvidence).getEntityAccess(
                SupplyChainSemanticModel.INVENTORY_LOT, AuthorizationOperation.WRITE,
                new AuthorizationOperationName("inventory.reconcile"));
        assertEquals(com.foundgine.core.abstractions.AuthorizationDecision.ALLOWED, allowed);
    }
    @Test
    void jpaAdapterPreservesCallerWarehouseScopeAndAlwaysRemainsReadOnly() {
        var metadata = new SupplyChainFoundgineModel().build();
        var caller = new com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization.Context(
                "tenant-a", Set.of(1, 2),
                com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization.Role.SUPPLY_CHAIN_MANAGER,
                false);
        var policy = AdvancedJpaPolicy.create(metadata, caller);
        assertTrue(!policy.canWriteEntity(SupplyChainSemanticModel.INVENTORY_LOT));
        var predicate = policy.getPredicate(SupplyChainSemanticModel.WAREHOUSE, AuthorizationOperation.READ);
        assertNotNull(predicate);
        assertEquals(com.foundgine.core.abstractions.AuthorizationPredicateKind.AND, predicate.kind());
        assertEquals(com.foundgine.core.abstractions.AuthorizationPredicateKind.OR, predicate.right().kind());
    }

    @Test
    void readIntentAndJpaAdaptersEnforceFluentRelationshipGrantsAndRemainReadOnly() {
        var analyst = AdvancedJpaPolicy.createReadPolicy("tenant-a", SupplyChainAuthorization.Role.ANALYST);
        var operator = AdvancedJpaPolicy.createReadPolicy("tenant-a", SupplyChainAuthorization.Role.WAREHOUSE_OPERATOR);
        assertTrue(analyst.canAccessRelationship(SupplyChainSemanticModel.SUPPLIER,
                SupplyChainSemanticModel.relationship("Supplier", "incidents")));
        assertTrue(operator.canAccessRelationship(SupplyChainSemanticModel.SUPPLIER,
                SupplyChainSemanticModel.relationship("Supplier", "certifications")));
        assertTrue(!operator.canAccessRelationship(SupplyChainSemanticModel.SUPPLIER,
                SupplyChainSemanticModel.relationship("Supplier", "incidents")));
        assertTrue(!operator.canWriteEntity(SupplyChainSemanticModel.INVENTORY_LOT));
        assertNotNull(analyst.getPredicate(SupplyChainSemanticModel.WAREHOUSE, AuthorizationOperation.READ));
    }

}
