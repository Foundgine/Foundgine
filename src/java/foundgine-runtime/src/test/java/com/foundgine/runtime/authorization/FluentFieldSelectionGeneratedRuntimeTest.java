package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class FluentFieldSelectionGeneratedRuntimeTest {
    record Customer(int id, String name, String email, List<Order> orders) {}
    record Order(int id) {}

    private static AuthorizationDeclarationIr.FieldSelection selection(
            AuthorizationDeclarationIr.FieldMode mode, String... members) {
        return new AuthorizationDeclarationIr.FieldSelection(mode, List.of(members));
    }

    private static AuthorizationDeclarationIr.Grant grant(
            List<AuthorizationDeclarationIr.Operation> operations,
            AuthorizationDeclarationIr.FieldSelection selection) {
        AuthorizationDeclarationIr.Scope scope = operations.contains(AuthorizationDeclarationIr.Operation.READ)
                ? AuthorizationDeclarationIr.Scope.ROOT : AuthorizationDeclarationIr.Scope.NONE;
        return new AuthorizationDeclarationIr.Grant("Customer", operations, scope,
                null, List.of(), List.of(), List.of(), List.of(), selection);
    }

    private static FoundgineAuthorizationModel generated(AuthorizationDeclarationIr.Role... roles) {
        return FoundgineAuthorizationModel.fromGeneratedDeclaration(
                new AuthorizationDeclarationIr(2, "Actor", List.of(),
                        List.of(new AuthorizationDeclarationIr.Entity("Customer", "Customer")),
                        List.of(roles), List.of()),
                Map.of("Customer", Customer.class));
    }

    private static ISemanticAuthorizationPolicy policy(FoundgineAuthorizationModel model, String... roles) {
        var identity = new AuthorizationIdentity(true, Set.of(roles), Map.of());
        return model.createPolicy(() -> identity);
    }

    private static FieldId field(String name) { return FieldId.create("Customer", name); }

    @Test
    void every_field_is_included_by_default() {
        var model = generated(new AuthorizationDeclarationIr.Role("reader", List.of(grant(
                List.of(AuthorizationDeclarationIr.Operation.READ), null))));
        var policy = policy(model, "reader");
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("Id")));
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("Name")));
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("Email")));
    }

    @Test
    void exclude_removes_only_the_named_field_under_both_semantic_and_declared_id_spellings() {
        var model = generated(new AuthorizationDeclarationIr.Role("reader", List.of(grant(
                List.of(AuthorizationDeclarationIr.Operation.READ),
                selection(AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL, "Email")))));
        var policy = policy(model, "reader");
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("Name")));
        assertFalse(policy.canAccessField(EntityId.create("Customer"), field("Email")));
        assertFalse(policy.canAccessField(EntityId.create("Customer"), field("email")));
    }

    @Test
    void allow_list_is_enforced_against_real_field_ids_in_both_naming_modes() {
        var model = generated(new AuthorizationDeclarationIr.Role("reader", List.of(grant(
                List.of(AuthorizationDeclarationIr.Operation.READ),
                selection(AuthorizationDeclarationIr.FieldMode.EXCLUDE_ALL, "Email")))));
        var policy = policy(model, "reader");
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("Email")));
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("email")));
        assertFalse(policy.canAccessField(EntityId.create("Customer"), field("Name")));
    }

    @Test
    void include_all_resets_prior_exclusions() {
        var builder = new FoundgineFieldSelectionBuilder<Customer>(AuthorizationDeclarationIr.FieldSelection.ALL);
        builder.excludeAll().include(Customer::id).includeAll();
        assertEquals(AuthorizationDeclarationIr.FieldSelection.ALL, builder.selection());
    }

    @Test
    void include_without_a_prior_exclusion_is_rejected() {
        var builder = new FoundgineFieldSelectionBuilder<Customer>(AuthorizationDeclarationIr.FieldSelection.ALL);
        assertThrows(IllegalStateException.class, () -> builder.include(Customer::id));
    }

    @Test
    void field_selection_alone_does_not_grant_read() {
        var model = generated(new AuthorizationDeclarationIr.Role("reader", List.of(grant(
                List.of(), selection(AuthorizationDeclarationIr.FieldMode.EXCLUDE_ALL, "Id")))));
        var policy = policy(model, "reader");
        assertFalse(policy.canAccessEntity(EntityId.create("Customer")));
        assertFalse(policy.canAccessField(EntityId.create("Customer"), field("Id")));
    }

    @Test
    void another_role_cannot_re_expose_a_field_excluded_by_an_active_role() {
        var restricted = grant(List.of(AuthorizationDeclarationIr.Operation.READ),
                selection(AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL, "Email"));
        var broad = grant(List.of(AuthorizationDeclarationIr.Operation.READ), null);
        var model = generated(new AuthorizationDeclarationIr.Role("restricted", List.of(restricted)),
                new AuthorizationDeclarationIr.Role("broad", List.of(broad)));
        var policy = policy(model, "restricted", "broad");
        assertTrue(policy.canAccessField(EntityId.create("Customer"), field("Name")));
        assertFalse(policy.canAccessField(EntityId.create("Customer"), field("Email")));
    }

    @Test
    void selection_also_restricts_writes() {
        var model = generated(new AuthorizationDeclarationIr.Role("editor", List.of(grant(
                List.of(AuthorizationDeclarationIr.Operation.UPDATE),
                selection(AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL, "Email")))));
        var policy = policy(model, "editor");
        assertTrue(policy.canWriteField(EntityId.create("Customer"), field("Name")));
        assertFalse(policy.canWriteField(EntityId.create("Customer"), field("Email")));
    }

    @Test
    void generated_declaration_rejects_typoed_and_relationship_members() {
        var typo = grant(List.of(AuthorizationDeclarationIr.Operation.READ),
                selection(AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL, "Eamil"));
        var typoDeclaration = new AuthorizationDeclarationIr(2, "Actor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Customer", "Customer")),
                List.of(new AuthorizationDeclarationIr.Role("reader", List.of(typo))), List.of());
        assertThrows(IllegalStateException.class, () -> FoundgineAuthorizationModel.fromGeneratedDeclaration(
                typoDeclaration, Map.of("Customer", Customer.class)));

        var relationship = grant(List.of(AuthorizationDeclarationIr.Operation.READ),
                selection(AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL, "Orders"));
        var relationshipDeclaration = new AuthorizationDeclarationIr(2, "Actor", List.of(),
                List.of(new AuthorizationDeclarationIr.Entity("Customer", "Customer")),
                List.of(new AuthorizationDeclarationIr.Role("reader", List.of(relationship))), List.of());
        assertThrows(IllegalStateException.class, () -> FoundgineAuthorizationModel.fromGeneratedDeclaration(
                relationshipDeclaration, Map.of("Customer", Customer.class)));
    }

    @Test
    void fluent_selection_builder_applies_exclude_and_allow_list_before_read_declaration() {
        var builder = new FoundgineFieldSelectionBuilder<Customer>(AuthorizationDeclarationIr.FieldSelection.ALL);
        assertEquals(selection(AuthorizationDeclarationIr.FieldMode.INCLUDE_ALL, "Email"),
                builder.exclude(Customer::email).selection());
        var allowList = new FoundgineFieldSelectionBuilder<Customer>(AuthorizationDeclarationIr.FieldSelection.ALL);
        assertEquals(selection(AuthorizationDeclarationIr.FieldMode.EXCLUDE_ALL, "Id", "Name"),
                allowList.excludeAll().include(Customer::id, Customer::name).selection());
    }
}
