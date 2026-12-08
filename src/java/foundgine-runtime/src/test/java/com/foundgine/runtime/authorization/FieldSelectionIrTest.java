package com.foundgine.runtime.authorization;

import com.foundgine.core.semantic.configuration.*;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIr.*;
import com.foundgine.runtime.authorization.generation.AuthorizationDeclarationIrJson;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Java implementation for the corresponding Foundgine field selection IR behaviour (schema version 2). */
final class FieldSelectionIrTest {
    static final class Customer {}
    private static final List<String> FIELDS = List.of("Id", "Name", "Email", "Phone");

    private static Set<String> allowed(FieldSelection selection) {
        var result = new java.util.TreeSet<String>();
        FIELDS.stream().filter(selection::allows).forEach(result::add);
        return result;
    }

    // --- selection semantics -------------------------------------------------------------------

    @Test
    void all_allows_everything_and_none_allows_nothing() {
        assertEquals(Set.of("Id", "Name", "Email", "Phone"), allowed(FieldSelection.ALL));
        assertEquals(Set.of(), allowed(FieldSelection.NONE));
    }

    @Test
    void exclude_removes_only_the_named_members() {
        assertEquals(Set.of("Id", "Name", "Phone"), allowed(FieldSelection.ALL.exclude("Email")));
    }

    @Test
    void exclude_all_then_include_is_an_allow_list() {
        assertEquals(Set.of("Id", "Name"), allowed(FieldSelection.NONE.include("Id", "Name")));
    }

    @Test
    void include_after_an_exclusion_restores_it() {
        assertEquals(Set.of("Id", "Name", "Email", "Phone"), allowed(FieldSelection.ALL.exclude("Email").include("Email")));
    }

    @Test
    void include_without_a_prior_exclusion_is_rejected_instead_of_silently_granting_everything() {
        assertThrows(IllegalStateException.class, () -> FieldSelection.ALL.include("Id"));
    }

    @Test
    void exceptions_are_sorted_and_distinct() {
        assertEquals(List.of("Email", "Id"), FieldSelection.ALL.exclude("Id", "Email", "Id").except());
    }

    @Test
    void the_unknown_member_is_governed_by_the_mode() {
        assertTrue(FieldSelection.ALL.exclude("Email").allows("Missing"));
        assertFalse(FieldSelection.NONE.include("Id").allows("Missing"));
    }

    // --- intersection: a field must be allowed by both sides -------------------------------------

    private static final List<FieldSelection> SAMPLES = List.of(
            FieldSelection.ALL, FieldSelection.NONE,
            FieldSelection.ALL.exclude("Email"), FieldSelection.ALL.exclude("Name", "Phone"),
            FieldSelection.NONE.include("Id", "Name"), FieldSelection.NONE.include("Name", "Email"));

    @Test
    void intersection_allows_exactly_what_both_sides_allow_for_every_mode_combination() {
        for (var left : SAMPLES) for (var right : SAMPLES) {
            var expected = new java.util.TreeSet<>(allowed(left));
            expected.retainAll(allowed(right));
            assertEquals(expected, allowed(left.intersect(right)), left + " ∩ " + right);
            assertEquals(expected, allowed(right.intersect(left)), right + " ∩ " + left);
        }
    }

    // --- schema gating --------------------------------------------------------------------------

    private static AuthorizationDeclarationIr declaration(int version, FieldSelection selection) {
        return new AuthorizationDeclarationIr(version, "Actor", List.of(),
                List.of(new Entity("Customer", Customer.class.getName())),
                List.of(new Role("r", List.of(new Grant("Customer", List.of(Operation.READ), Scope.ROOT, null,
                        List.of(), List.of(), List.of(), List.of(), selection)))), List.of());
    }

    @Test
    void a_field_selection_requires_schema_version_2_or_later() {
        var selection = FieldSelection.ALL.exclude("Email");
        assertFalse(declaration(1, selection).validate().isEmpty());
        assertTrue(declaration(AuthorizationDeclarationIr.FIELD_SELECTIONS_SCHEMA_VERSION, selection).validate().isEmpty());
        assertTrue(declaration(AuthorizationDeclarationIr.CAPABILITY_CONDITIONS_SCHEMA_VERSION, selection).validate().isEmpty());
        assertTrue(declaration(1, null).validate().isEmpty());
    }

    @Test
    void a_blank_member_is_rejected() {
        assertFalse(declaration(2, new FieldSelection(FieldMode.INCLUDE_ALL, List.of(" "))).validate().isEmpty());
    }

    @Test
    void normalize_keeps_the_selection_in_canonical_order() {
        var normalized = declaration(2, new FieldSelection(FieldMode.INCLUDE_ALL, List.of("Name", "Email"))).normalize();
        assertEquals(List.of("Email", "Name"), normalized.roles().get(0).grants().get(0).fieldSelection().except());
    }

    // --- JSON ------------------------------------------------------------------------------------

    private static final String JSON = """
            {"schemaVersion":%d,"actorType":"Actor","claims":[],
             "entities":[{"semanticId":"Customer","sourceType":"%s"}],
             "roles":[{"name":"r","grants":[{"entityId":"Customer","operations":["read"],"scope":"root","capabilities":[]%s}]}],
             "overlays":[]}
            """;
    private static AuthorizationDeclarationIr read(int version, String extra) {
        return AuthorizationDeclarationIrJson.deserialize(JSON.formatted(version, Customer.class.getName(), extra));
    }
    private static FieldSelection selectionOf(AuthorizationDeclarationIr ir) { return ir.roles().get(0).grants().get(0).fieldSelection(); }

    @Test
    void a_declaration_without_a_selection_reads_as_before() {
        assertNull(selectionOf(read(1, "")));
    }

    @Test
    void the_reader_reads_both_modes() {
        var includeAll = selectionOf(read(2, ",\"fieldSelection\":{\"mode\":\"includeAll\",\"except\":[\"Email\",\"Id\"]}"));
        assertEquals(FieldMode.INCLUDE_ALL, includeAll.mode());
        assertEquals(List.of("Email", "Id"), includeAll.except());
        var excludeAll = selectionOf(read(2, ",\"fieldSelection\":{\"mode\":\"excludeAll\",\"except\":[]}"));
        assertEquals(FieldMode.EXCLUDE_ALL, excludeAll.mode());
        assertEquals(List.of(), excludeAll.except());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            ",\"fieldSelection\":null",
            ",\"fieldSelection\":[]",
            ",\"fieldSelection\":{\"except\":[]}",
            ",\"fieldSelection\":{\"mode\":\"everything\",\"except\":[]}",
            ",\"fieldSelection\":{\"mode\":\"INCLUDEALL\",\"except\":[]}",
            ",\"fieldSelection\":{\"mode\":\"includeAll\"}",
            ",\"fieldSelection\":{\"mode\":\"includeAll\",\"except\":\"Email\"}",
            ",\"fieldSelection\":{\"mode\":\"includeAll\",\"except\":[1]}",
            ",\"fieldSelection\":{\"mode\":\"includeAll\",\"except\":[null]}"})
    void a_malformed_selection_is_refused_never_dropped(String extra) {
        assertThrows(IllegalArgumentException.class, () -> read(2, extra));
    }

    @Test
    void a_selection_in_a_version_1_document_reads_but_fails_validation() {
        var ir = read(1, ",\"fieldSelection\":{\"mode\":\"includeAll\",\"except\":[\"Email\"]}");
        assertFalse(ir.validate().isEmpty());
        assertThrows(IllegalStateException.class, ir::resolveOverlays);
    }

    // --- overlays --------------------------------------------------------------------------------

    private static AuthorizationDeclarationIr withOverlay(OverlayOperation operation, FieldSelection target, FieldSelection source) {
        Role a = new Role("a", List.of(new Grant("Customer", List.of(Operation.READ, Operation.UPDATE), Scope.ROOT, null,
                List.of(), List.of(), List.of(), List.of(), target)));
        Role b = new Role("b", List.of(new Grant("Customer", List.of(Operation.READ), Scope.ROOT, null,
                List.of(), List.of(), List.of(), List.of(), source)));
        return new AuthorizationDeclarationIr(2, "Actor", List.of(), List.of(new Entity("Customer", Customer.class.getName())),
                List.of(a, b), List.of(new Overlay(operation, "a", "b")));
    }
    private static Grant resolvedGrantOfA(AuthorizationDeclarationIr ir) {
        return ir.resolveOverlays().roles().stream().filter(r -> r.name().equals("a")).findFirst().orElseThrow().grants().get(0);
    }

    @Test
    void narrow_intersects_the_two_selections() {
        var grant = resolvedGrantOfA(withOverlay(OverlayOperation.NARROW,
                FieldSelection.ALL.exclude("Email"), FieldSelection.ALL.exclude("Phone")));
        assertEquals(Set.of("Id", "Name"), allowed(grant.fieldSelection()));
    }

    @Test
    void narrow_keeps_a_one_sided_selection_so_it_can_never_be_lost() {
        var onlyTarget = resolvedGrantOfA(withOverlay(OverlayOperation.NARROW, FieldSelection.ALL.exclude("Email"), null));
        assertEquals(Set.of("Id", "Name", "Phone"), allowed(onlyTarget.fieldSelection()));
        var onlySource = resolvedGrantOfA(withOverlay(OverlayOperation.NARROW, null, FieldSelection.ALL.exclude("Email")));
        assertEquals(Set.of("Id", "Name", "Phone"), allowed(onlySource.fieldSelection()));
    }

    @Test
    void narrow_with_an_allow_list_and_an_exclusion_yields_the_difference() {
        var grant = resolvedGrantOfA(withOverlay(OverlayOperation.NARROW,
                FieldSelection.NONE.include("Id", "Name", "Email"), FieldSelection.ALL.exclude("Email")));
        assertEquals(Set.of("Id", "Name"), allowed(grant.fieldSelection()));
    }

    @Test
    void override_replaces_the_selection_with_the_sources() {
        var grant = resolvedGrantOfA(withOverlay(OverlayOperation.OVERRIDE,
                FieldSelection.ALL.exclude("Email"), FieldSelection.NONE.include("Id")));
        assertEquals(Set.of("Id"), allowed(grant.fieldSelection()));
    }
}
