package com.foundgine.samples.supplychain;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.samples.supplychain.jpa.SupplyChainPolicy;
import com.foundgine.samples.supplychain.model.SupplyChainFoundgineModel;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FluentAuthorizationDeclarationTest {
    @Test
    void starterModelCompilesItsFluentAuthorizationDeclaration() {
        var model = new SupplyChainFoundgineModel();
        var authorization = FoundgineAuthorization.buildAuthorization(model);

        assertTrue(authorization.roles().containsAll(
                Set.of("CUSTOMER", "ANALYST", "WAREHOUSE_OPERATOR", "SUPPLY_CHAIN_MANAGER")));
        assertTrue(authorization.readableEntities("CUSTOMER").contains("Product"));
        assertTrue(authorization.readableEntities("CUSTOMER").stream().noneMatch("Supplier"::equals));
    }

    @Test
    void runtimeAdapterPreservesFluentEntityFieldAndWarehouseWriteDecisions() {
        var model = new SupplyChainFoundgineModel();
        var metadata = model.build();
        var declaration = FoundgineAuthorization.buildAuthorization(model);
        for (var role : Authorization.Role.values()) {
            var caller = new Authorization.Context("tenant-a", Set.of(1, 2), role, false);
            var identity = new AuthorizationIdentity(true, Set.of(role.name()), Map.of("tenant_id", "tenant-a"));
            var fluent = declaration.createPolicy(() -> identity);
            var adapter = SupplyChainPolicy.create(metadata, caller);
            for (var entity : metadata.entities()) {
                assertEquals(adapter.canAccessEntity(entity.entityId()), fluent.canAccessEntity(entity.entityId()),
                        "entity " + entity.name() + " for " + role);
                assertEquals(adapter.canWriteEntity(entity.entityId()), fluent.canWriteEntity(entity.entityId()),
                        "write entity " + entity.name() + " for " + role);
                if (!fluent.canAccessEntity(entity.entityId())) continue;
                for (var field : entity.effectiveFields()) {
                    assertEquals(adapter.canAccessField(entity.entityId(), field.id()),
                            fluent.canAccessField(entity.entityId(), field.id()),
                            "field " + entity.name() + "." + field.name() + " for " + role);
                    assertEquals(adapter.canWriteField(entity.entityId(), field.id()),
                            fluent.canWriteField(entity.entityId(), field.id()),
                            "write field " + entity.name() + "." + field.name() + " for " + role);
                }
            }
        }
    }

    @Test
    void tenantScopedDeclarationsKeepTheirRowPredicate() {
        var authorization = FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());
        var identity = new AuthorizationIdentity(true, Set.of("ANALYST"), Map.of("tenant_id", "tenant-a"));
        var policy = authorization.createPolicy(() -> identity);
        var supplier = com.foundgine.core.abstractions.EntityId.create("Supplier");
        var warehouse = com.foundgine.core.abstractions.EntityId.create("Warehouse");
        assertNotNull(policy.getPredicate(supplier, AuthorizationOperation.READ));
        assertNotNull(policy.getPredicate(warehouse, AuthorizationOperation.READ));
    }

    @Test
    void multiWarehouseScopeIsAndedWithTenantAndEmptyScopeDeniesWarehouseRows() {
        var metadata = new SupplyChainFoundgineModel().build();
        var caller = new Authorization.Context("tenant-a", Set.of(10, 12, 13), Authorization.Role.ANALYST, false);
        var policy = SupplyChainPolicy.create(metadata, caller);
        var warehouse = com.foundgine.core.abstractions.EntityId.create("Warehouse");
        var predicate = policy.getPredicate(warehouse, AuthorizationOperation.READ);
        assertNotNull(predicate);
        assertEquals(com.foundgine.core.abstractions.AuthorizationPredicateKind.AND, predicate.kind());
        assertEquals(com.foundgine.core.abstractions.AuthorizationPredicateKind.OR, predicate.right().kind());
        assertNotNull(policy.getPredicate(warehouse, AuthorizationOperation.WRITE));

        var empty = new Authorization.Context("tenant-a", Set.of(), Authorization.Role.ANALYST, false);
        var denied = SupplyChainPolicy.create(metadata, empty).getPredicate(warehouse, AuthorizationOperation.READ);
        assertEquals(com.foundgine.core.abstractions.AuthorizationPredicateKind.AND, denied.kind());
        assertEquals("false", denied.right().value());
    }

    @Test
    void readOnlyModeRemainsAnApplicationRuntimeGate() {
        var metadata = new SupplyChainFoundgineModel().build();
        var readOnlyCaller = new Authorization.Context("tenant-a", Set.of(1), Authorization.Role.WAREHOUSE_OPERATOR, true);
        var adapter = SupplyChainPolicy.create(metadata, readOnlyCaller);
        var warehouse = java.util.stream.StreamSupport.stream(metadata.entities().spliterator(), false)
                .filter(e -> e.name().equals("Warehouse")).findFirst().orElseThrow();
        assertTrue(!adapter.canWriteEntity(warehouse.entityId()));
    }
}
