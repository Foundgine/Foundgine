package com.foundgine.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.planning.ExecutionOperation;
import com.foundgine.core.semantic.planning.SemanticPlanAuthorizationBinding;
import com.foundgine.core.semantic.query.*;
import com.foundgine.core.semantic.security.SecurityInvariantIds;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

/** Mirrors ExecutionManifestTests.cs, including the expected fingerprint. */
class ExecutionManifestTest {
    private static final String EXPECTED = "fbcc9a63b6ae252d66efd0d219b498a15694d0c73cfdbb1e377175c3415da53e";
    private static final RelationshipId ORDERS = new RelationshipId(7);

    @Test
    void fingerprintMatchesTheSharedValue() {
        assertEquals(EXPECTED, ExecutionManifest.from(ir(true, false, "TenantId", "active")).fingerprint());
    }

    @Test
    void readsThroughRelationshipsAreListed() {
        var reads =
                ExecutionManifest.from(ir(true, false, "TenantId", "active")).nodes().get(0).reads()
                        .stream()
                        .map(
                                x ->
                                        x.path().stream()
                                                        .map(p -> Long.toString(p.value()))
                                                        .collect(Collectors.joining("."))
                                                + ":"
                                                + (x.field() == null ? "" : x.field().value()))
                        .toList();
        assertEquals(List.of("7:", "7:4", ":2"), reads);
    }

    @Test
    void aRelationshipWithoutARecordedRuleIsRefused() {
        assertThrows(
                IllegalStateException.class,
                () -> ExecutionManifest.from(ir(false, false, "TenantId", "active")));
    }

    @Test
    void aChangedRowRuleChangesTheFingerprint() {
        assertNotEquals(EXPECTED, ExecutionManifest.from(ir(true, false, "OtherId", "active")).fingerprint());
    }

    @Test
    void andChangedToOrChangesTheFingerprint() {
        assertNotEquals(EXPECTED, ExecutionManifest.from(ir(true, true, "TenantId", "active")).fingerprint());
    }

    @Test
    void floatingPointValuesHaveASharedCanonicalForm() {
        var baseline = ExecutionManifest.from(ir(true, false, "TenantId", "active")).fingerprint();
        assertNotEquals(baseline, ExecutionManifest.from(ir(true, false, "TenantId", 1.5d)).fingerprint());
        assertNotEquals(baseline, ExecutionManifest.from(ir(true, false, "TenantId", 1.5f)).fingerprint());
    }

    private static ExecutionIR ir(
            boolean recordRule, boolean useOr, String tenantMember, Object value) {
        var rule =
                AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.resourceParameter("row"), "TenantId"),
                        AuthorizationPredicate.member(
                                AuthorizationPredicate.contextParameter("context"), tenantMember));
        List<SemanticFilterExpression> parts =
                List.of(
                        new SemanticFieldFilter(new FieldId(2), SemanticFilterOperator.EQ, value),
                        new SemanticRelationshipFilter(
                                ORDERS,
                                SemanticRelationshipQuantifier.SOME,
                                new SemanticFieldFilter(
                                        new FieldId(4), SemanticFilterOperator.IN, List.of(1, 2))));
        SemanticFilterExpression filter =
                useOr ? new SemanticOrFilter(parts) : new SemanticAndFilter(parts);
        var options =
                new SemanticQueryOptions(
                        filter,
                        null,
                        null,
                        null,
                        null,
                        recordRule ? List.of(new RelatedRowAuthorization(ORDERS, rule)) : null);
        var child =
                new ExecutionIRNode(
                        2, ExecutionOperation.TRAVERSE, new EntityId(2), List.of(new FieldId(4)),
                        ORDERS, null, List.of(), null, rule, null);
        var root =
                new ExecutionIRNode(
                        1, ExecutionOperation.SCAN, new EntityId(1),
                        List.of(new FieldId(2), new FieldId(1)), null, null, List.of(child),
                        options, rule, null);
        return new ExecutionIR(
                root,
                List.of(
                        SecurityInvariantIds.PARAMETERIZED_VALUES,
                        SecurityInvariantIds.AUTHORIZATION_REQUIRED),
                new SemanticPlanAuthorizationBinding("test-contract", "test-authorization"));
    }
}
