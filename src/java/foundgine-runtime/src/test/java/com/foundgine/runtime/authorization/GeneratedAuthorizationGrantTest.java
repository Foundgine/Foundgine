package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GeneratedAuthorizationGrantTest {
    static final class Product {}

    @Test
    void generatedPolicyEnforcesEntityFieldRelationshipAndNamedCapabilityGrants() {
        var grant = new AuthorizationDeclarationIr.Grant("Product",
                List.of(AuthorizationDeclarationIr.Operation.READ, AuthorizationDeclarationIr.Operation.UPDATE),
                AuthorizationDeclarationIr.Scope.ROOT, null,
                List.of(new AuthorizationDeclarationIr.MemberGrant("Name", List.of(AuthorizationDeclarationIr.Operation.READ, AuthorizationDeclarationIr.Operation.UPDATE))),
                List.of(new AuthorizationDeclarationIr.MemberGrant("Orders", List.of(AuthorizationDeclarationIr.Operation.READ))),
                List.of("Product.Approve"));
        var declaration = new AuthorizationDeclarationIr(1, "ShopActor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Product", Product.class.getName())),
                List.of(new AuthorizationDeclarationIr.Role("manager", List.of(grant)),
                        new AuthorizationDeclarationIr.Role("auditor", List.of(new AuthorizationDeclarationIr.Grant("Product",
                                List.of(AuthorizationDeclarationIr.Operation.READ), AuthorizationDeclarationIr.Scope.ROOT, null,
                                List.of(), List.of(), List.of())))), List.of()).normalize();
        var model = FoundgineAuthorizationModel.fromGeneratedDeclaration(declaration, Map.of(Product.class.getName(), Product.class));
        var identity = new AuthorizationIdentity(true, Set.of("manager", "auditor"), Map.of());
        var policy = model.createPolicy(() -> identity);
        var entity = EntityId.create("Product");
        assertTrue(policy.canAccessEntity(entity));
        assertTrue(policy.canWriteEntity(entity));
        assertTrue(policy.canAccessField(entity, FieldId.create("Product", "Name")));
        assertTrue(policy.canWriteField(entity, FieldId.create("Product", "Name")));
        assertFalse(policy.canAccessField(entity, FieldId.create("Product", "Price")));
        assertTrue(policy.canAccessRelationship(entity, RelationshipId.create("Product", "Orders")));
        assertFalse(policy.canAccessRelationship(entity, RelationshipId.create("Product", "Supplier")));
        assertEquals(AuthorizationDecision.ALLOWED, policy.getEntityAccess(entity, AuthorizationOperation.WRITE, new AuthorizationOperationName("Product.Approve")));
        assertEquals(AuthorizationDecision.DENIED, policy.getEntityAccess(entity, AuthorizationOperation.WRITE, new AuthorizationOperationName("Product.Delete")));
    }
}
