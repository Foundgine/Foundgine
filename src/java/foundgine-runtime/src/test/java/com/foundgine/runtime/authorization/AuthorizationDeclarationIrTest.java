package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AuthorizationDeclarationIrTest {
    @Test
    void accepts_valid_root_read_contract() {
        var predicate = new AuthorizationDeclarationIr.Equal(
                new AuthorizationDeclarationIr.Resource("Id"),
                new AuthorizationDeclarationIr.Actor("CustomerId"));
        var grant = new AuthorizationDeclarationIr.Grant("Customer",
                List.of(AuthorizationDeclarationIr.Operation.READ), AuthorizationDeclarationIr.Scope.ROOT,
                predicate, List.of(), List.of(), List.of());
        var ir = new AuthorizationDeclarationIr(1, "ShopActor",
                List.of(new AuthorizationDeclarationIr.Claim("CustomerId", "customer_id", AuthorizationDeclarationIr.ScalarType.INT32)),
                List.of(new AuthorizationDeclarationIr.Entity("Customer", "Shop.Customer")),
                List.of(new AuthorizationDeclarationIr.Role("customer", List.of(grant))), List.of());
        assertTrue(ir.validate().isEmpty());
    }

    @Test
    void normalizes_declarations_deterministically() {
        var ir = new AuthorizationDeclarationIr(1, "ShopActor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Z", "Shop.Z"), new AuthorizationDeclarationIr.Entity("A", "Shop.A")),
                List.of(new AuthorizationDeclarationIr.Role("z-role", List.of()), new AuthorizationDeclarationIr.Role("a-role", List.of())), List.of());
        var normalized = ir.normalize();
        assertEquals(List.of("A", "Z"), normalized.entities().stream().map(AuthorizationDeclarationIr.Entity::semanticId).toList());
        assertEquals(List.of("a-role", "z-role"), normalized.roles().stream().map(AuthorizationDeclarationIr.Role::name).toList());
    }

    @Test
    void rejects_unknown_entity_and_root_without_read() {
        var grant = new AuthorizationDeclarationIr.Grant("Missing", List.of(),
                AuthorizationDeclarationIr.Scope.ROOT, null, List.of(), List.of(), List.of());
        var ir = new AuthorizationDeclarationIr(1, "ShopActor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Customer", "Shop.Customer")),
                List.of(new AuthorizationDeclarationIr.Role("customer", List.of(grant))), List.of());
        var errors = ir.validate();
        assertTrue(errors.stream().anyMatch(x -> x.contains("unknown entity 'Missing'")));
        assertTrue(errors.stream().anyMatch(x -> x.contains("root scope")));
    }

    @Test
    void narrows_role_by_intersecting_operations_members_and_capabilities() {
        var broad = new AuthorizationDeclarationIr.Grant("Product",
                List.of(AuthorizationDeclarationIr.Operation.READ, AuthorizationDeclarationIr.Operation.UPDATE),
                AuthorizationDeclarationIr.Scope.ROOT, null,
                List.of(new AuthorizationDeclarationIr.MemberGrant("Name", List.of(AuthorizationDeclarationIr.Operation.READ, AuthorizationDeclarationIr.Operation.UPDATE)),
                        new AuthorizationDeclarationIr.MemberGrant("Price", List.of(AuthorizationDeclarationIr.Operation.READ))),
                List.of(), List.of("Product.Edit", "Product.Approve"));
        var constraint = new AuthorizationDeclarationIr.Grant("Product",
                List.of(AuthorizationDeclarationIr.Operation.READ), AuthorizationDeclarationIr.Scope.NESTED,
                new AuthorizationDeclarationIr.Equal(new AuthorizationDeclarationIr.Actor("TenantId"), new AuthorizationDeclarationIr.Resource("TenantId")),
                List.of(new AuthorizationDeclarationIr.MemberGrant("Name", List.of(AuthorizationDeclarationIr.Operation.READ))),
                List.of(), List.of("Product.Approve"));
        var ir = new AuthorizationDeclarationIr(1, "Actor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Product", "sample.Product")),
                List.of(new AuthorizationDeclarationIr.Role("base", List.of(broad)), new AuthorizationDeclarationIr.Role("constraint", List.of(constraint))),
                List.of(new AuthorizationDeclarationIr.Overlay(AuthorizationDeclarationIr.OverlayOperation.NARROW, "base", "constraint")));

        var resolved = ir.resolveOverlays();
        var grant = resolved.roles().stream().filter(x -> x.name().equals("base")).findFirst().orElseThrow().grants().getFirst();
        assertEquals(List.of(AuthorizationDeclarationIr.Operation.READ), grant.operations());
        assertEquals(AuthorizationDeclarationIr.Scope.NESTED, grant.scope());
        assertEquals(List.of("Name"), grant.fields().stream().map(AuthorizationDeclarationIr.MemberGrant::member).toList());
        assertEquals(List.of("Product.Approve"), grant.capabilities());
        assertNotNull(grant.predicate());
        assertTrue(resolved.overlays().isEmpty());
    }

    @Test
    void add_overlay_reports_duplicate_entity_conflicts() {
        var grant = new AuthorizationDeclarationIr.Grant("Product", List.of(AuthorizationDeclarationIr.Operation.READ),
                AuthorizationDeclarationIr.Scope.ROOT, null, List.of(), List.of(), List.of());
        var ir = new AuthorizationDeclarationIr(1, "Actor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Product", "sample.Product")),
                List.of(new AuthorizationDeclarationIr.Role("base", List.of(grant)), new AuthorizationDeclarationIr.Role("extra", List.of(grant))),
                List.of(new AuthorizationDeclarationIr.Overlay(AuthorizationDeclarationIr.OverlayOperation.ADD, "base", "extra")));
        var error = assertThrows(IllegalStateException.class, ir::resolveOverlays);
        assertTrue(error.getMessage().contains("add conflict"));
    }


    @Test
    void normalization_preserves_overlay_order_because_it_is_semantic() {
        var ir = new AuthorizationDeclarationIr(1, "Actor", List.of(), List.of(),
                List.of(new AuthorizationDeclarationIr.Role("base", List.of()), new AuthorizationDeclarationIr.Role("a", List.of()), new AuthorizationDeclarationIr.Role("b", List.of())),
                List.of(new AuthorizationDeclarationIr.Overlay(AuthorizationDeclarationIr.OverlayOperation.OVERRIDE, "base", "a"),
                        new AuthorizationDeclarationIr.Overlay(AuthorizationDeclarationIr.OverlayOperation.ADD, "base", "b")));
        var normalized = ir.normalize();
        assertEquals(List.of(AuthorizationDeclarationIr.OverlayOperation.OVERRIDE, AuthorizationDeclarationIr.OverlayOperation.ADD),
                normalized.overlays().stream().map(AuthorizationDeclarationIr.Overlay::operation).toList());
    }


    @Test
    void none_scope_does_not_become_a_query_root_after_generated_binding() {
        var grant = new AuthorizationDeclarationIr.Grant("Product", List.of(AuthorizationDeclarationIr.Operation.CREATE),
                AuthorizationDeclarationIr.Scope.NONE, null, List.of(), List.of(), List.of());
        var declaration = new AuthorizationDeclarationIr(1, "Actor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Product", "sample.Product")),
                List.of(new AuthorizationDeclarationIr.Role("writer", List.of(grant))), List.of());
        var model = FoundgineAuthorizationModel.fromGeneratedDeclaration(declaration,
                java.util.Map.of("sample.Product", Product.class));
        assertTrue(model.rootRoles("Product").isEmpty());
    }

    static final class Product {}


    @Test
    void narrow_with_disjoint_explicit_field_sets_fails_closed_by_removing_entity_grant() {
        var base = new AuthorizationDeclarationIr.Grant("Product", List.of(AuthorizationDeclarationIr.Operation.READ),
                AuthorizationDeclarationIr.Scope.ROOT, null,
                List.of(new AuthorizationDeclarationIr.MemberGrant("Name", List.of(AuthorizationDeclarationIr.Operation.READ))), List.of(), List.of());
        var constraint = new AuthorizationDeclarationIr.Grant("Product", List.of(AuthorizationDeclarationIr.Operation.READ),
                AuthorizationDeclarationIr.Scope.ROOT, null,
                List.of(new AuthorizationDeclarationIr.MemberGrant("Price", List.of(AuthorizationDeclarationIr.Operation.READ))), List.of(), List.of());
        var ir = new AuthorizationDeclarationIr(1, "Actor", List.of(), List.of(new AuthorizationDeclarationIr.Entity("Product", "sample.Product")),
                List.of(new AuthorizationDeclarationIr.Role("base", List.of(base)), new AuthorizationDeclarationIr.Role("constraint", List.of(constraint))),
                List.of(new AuthorizationDeclarationIr.Overlay(AuthorizationDeclarationIr.OverlayOperation.NARROW, "base", "constraint")));
        var resolved = ir.resolveOverlays();
        assertTrue(resolved.roles().stream().filter(x -> x.name().equals("base")).findFirst().orElseThrow().grants().isEmpty());
    }


    @Test
    void generated_model_factory_applies_resolved_overlay_before_policy_creation() {
        var baseGrant = new AuthorizationDeclarationIr.Grant("Product", List.of(AuthorizationDeclarationIr.Operation.READ),
                AuthorizationDeclarationIr.Scope.ROOT, null, List.of(), List.of(), List.of());
        var constraint = new AuthorizationDeclarationIr.Grant("Product", List.of(AuthorizationDeclarationIr.Operation.READ),
                AuthorizationDeclarationIr.Scope.NESTED, null, List.of(), List.of(), List.of());
        var declaration = new AuthorizationDeclarationIr(1, "Actor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Product", "sample.Product")),
                List.of(new AuthorizationDeclarationIr.Role("base", List.of(baseGrant)), new AuthorizationDeclarationIr.Role("constraint", List.of(constraint))),
                List.of(new AuthorizationDeclarationIr.Overlay(AuthorizationDeclarationIr.OverlayOperation.NARROW, "base", "constraint")));
        var model = FoundgineAuthorizationModel.fromGeneratedDeclaration(declaration, java.util.Map.of("sample.Product", Product.class));
        assertTrue(model.rootRoles("Product").isEmpty());
    }

}
