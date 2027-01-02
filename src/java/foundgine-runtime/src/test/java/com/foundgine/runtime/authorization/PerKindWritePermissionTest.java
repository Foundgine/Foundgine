package com.foundgine.runtime.authorization;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.planning.mutation.MutationKind;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr.Operation;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Granting one kind of change must not grant the others. */
class PerKindWritePermissionTest {
    static final class Product {}

    private static List<MutationKind> allowed(Operation... operations) {
        var grant = new AuthorizationDeclarationIr.Grant("Product", java.util.stream.Stream.concat(java.util.stream.Stream.of(Operation.READ), Arrays.stream(operations)).toList(),
                AuthorizationDeclarationIr.Scope.ROOT, null, List.of(), List.of(), List.of());
        var declaration = new AuthorizationDeclarationIr(1, "ShopActor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Product", Product.class.getName())),
                List.of(new AuthorizationDeclarationIr.Role("r", List.of(grant))), List.of()).normalize();
        var identity = new AuthorizationIdentity(true, Set.of("r"), Map.of());
        var policy = FoundgineAuthorizationModel
                .fromGeneratedDeclaration(declaration, Map.of(Product.class.getName(), Product.class))
                .createPolicy(() -> identity);
        return Arrays.stream(MutationKind.values())
                .filter(kind -> policy.canMutateEntity(EntityId.create("Product"), kind))
                .toList();
    }

    @Test
    void eachGrantAllowsOnlyItsOwnKind() {
        assertEquals(List.of(MutationKind.CREATE), allowed(Operation.CREATE));
        assertEquals(List.of(MutationKind.UPDATE), allowed(Operation.UPDATE));
        assertEquals(List.of(MutationKind.DELETE), allowed(Operation.DELETE));
    }

    @Test
    void upsertNeedsBothCreateAndUpdate() {
        assertEquals(List.of(MutationKind.CREATE, MutationKind.UPDATE, MutationKind.UPSERT),
                allowed(Operation.CREATE, Operation.UPDATE));
    }
}
