package com.foundgine.core.semantic.resolution;

import static org.junit.jupiter.api.Assertions.*;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.*;
import com.foundgine.core.semantic.intent.ReadSelection;
import com.foundgine.core.semantic.intent.ReadIntentCompiler;

import org.junit.jupiter.api.Test;

import java.util.*;

/** Two relationships may share one target type; the role chosen by grounding must survive. */
class LexicalRoleGroundingTest {
    private static final EntityId CUSTOMER = new EntityId(1);
    private static final EntityId ADDRESS = new EntityId(2);
    private static final RelationshipId BILLING = new RelationshipId(11);
    private static final RelationshipId SHIPPING = new RelationshipId(12);

    private static SemanticContractSnapshot contract(boolean billingFirst, boolean traversal) {
        var model = new SemanticModelBuilder()
                .entity(CUSTOMER, "Customer", e -> {
                    e.identity(new FieldId(101), "Id");
                    for (var id : billingFirst ? List.of(BILLING, SHIPPING) : List.of(SHIPPING, BILLING))
                        e.relationship(id, id.equals(BILLING) ? "Billing" : "Shipping",
                                ADDRESS, RelationshipCardinality.ONE);
                })
                .entity(ADDRESS, "Address", e -> e.identity(new FieldId(201), "Id")
                        .field(new FieldId(202), "City", String.class));
        if (traversal) model.traversal(CUSTOMER, "Destination", SHIPPING);
        return model.build().freeze().createSnapshot();
    }

    private static SemanticLexicalResolver resolver(SemanticContractSnapshot c) {
        return new SemanticLexicalResolver(c, new SemanticContractLexicalCandidateSource(c));
    }

    private static List<String> cityParents(SemanticContractSnapshot c, String expression) {
        return new SemanticLexicalReadIntentGrounder(c, resolver(c)).ground(expression)
                .selections().stream()
                .filter(s -> s.effectiveChildren().stream().anyMatch(x -> "City".equals(x.field())))
                .map(ReadSelection::relationship)
                .toList();
    }

    @Test
    void cityStaysUnderTheNamedRoleInEitherDeclarationOrder() {
        for (boolean billingFirst : new boolean[] {true, false})
            for (String role : List.of("Shipping", "Billing"))
                for (String q : List.of(role + " City", "Customer " + role + " City"))
                    assertEquals(List.of(role), cityParents(contract(billingFirst, false), q),
                            q + " billingFirst=" + billingFirst);
    }

    @Test
    void bothNamedRolesArePreservedAsSiblingPathsInEitherOrder() {
        for (boolean billingFirst : new boolean[] {true, false})
            for (String q : List.of("Shipping City Billing City", "Billing City Shipping City")) {
                var selections = new SemanticLexicalReadIntentGrounder(
                        contract(billingFirst, false), resolver(contract(billingFirst, false))).ground(q).selections();
                var cityBranches = selections.stream()
                        .filter(s -> s.effectiveChildren().stream().anyMatch(x -> "City".equals(x.field())))
                        .sorted(Comparator.comparing(ReadSelection::relationship))
                        .toList();
                assertEquals(List.of("Billing", "Shipping"),
                        cityBranches.stream().map(ReadSelection::relationship).toList(),
                        q + " billingFirst=" + billingFirst);
                cityBranches.forEach(branch -> assertEquals(List.of("City"),
                        branch.effectiveChildren().stream().map(ReadSelection::field).toList()));
            }
    }

    @Test
    void bothNamedRolesSurviveCompilationIntoTheOperationGraph() {
        var c = contract(true, false);
        var intent = new SemanticLexicalReadIntentGrounder(c, resolver(c))
                .ground("Shipping City Billing City");
        var graph = new ReadIntentCompiler(c).compileOperationGraph(intent);
        var traversed = graph.nodes().stream()
                .map(n -> n.viaRelationship())
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());

        assertEquals(Set.of(BILLING, SHIPPING), traversed);
        assertEquals(2, graph.nodes().stream().filter(n -> n.entityId().equals(ADDRESS)).count());
    }

    @Test
    void unnamedRoleAsksAndOffersBothCityPaths() {
        for (boolean billingFirst : new boolean[] {true, false}) {
            var d = resolver(contract(billingFirst, false)).ground("Customer City");
            assertEquals(GroundingOutcome.REQUIRES_CLARIFICATION, d.outcome());
            var routes = d.competingInterpretations().stream()
                    .filter(i -> i.steps().get(1).candidate().kind() == SemanticLexicalCandidateKind.FIELD)
                    .map(i -> i.steps().get(1).bridgingPath().get(0).relationshipId())
                    .collect(java.util.stream.Collectors.toSet());
            assertEquals(Set.of(BILLING, SHIPPING), routes);
        }
    }

    @Test
    void traversalStepIsNotDroppedFromTheIntent() {
        assertEquals(List.of("Shipping"),
                cityParents(contract(true, true), "Customer Destination City"));
    }

    @Test
    void shortTokenIsNotMatchedToAnySuffixOfALongerString() {
        var source = new SemanticContractLexicalCandidateSource(contract(true, false));
        var hits = source.retrieve(new SemanticLexicalRequest(
                "City", null, List.of(SemanticLexicalCandidateKind.RELATIONSHIP), 50));
        assertTrue(hits.stream().allMatch(h -> h.score() < .5), hits.toString());
    }

    @Test
    void duplicateHitsDoNotHideACompetingMeaning() {
        var c = new SemanticModelBuilder()
                .entity(CUSTOMER, "Customer", e -> e.identity(new FieldId(101), "Id")
                        .field(new FieldId(102), "Enabled", Boolean.class)
                        .field(new FieldId(103), "Recent", Boolean.class))
                .build().freeze().createSnapshot();
        var hits = List.of(field("Enabled", 102, .9), field("Enabled", 102, .8975),
                field("Recent", 103, .895));
        ISemanticLexicalCandidateSource source =
                r -> hits.stream().limit(r.limit()).toList();
        var d = new SemanticLexicalResolver(c, source, 1, 4, .03, 16, 1000, 5000L, 5000L, null).ground("active");
        assertEquals(GroundingOutcome.REQUIRES_CLARIFICATION, d.outcome(), d.reason());
    }

    private static SemanticLexicalCandidate field(String name, long id, double score) {
        return new SemanticLexicalCandidate("active", SemanticLexicalCandidateKind.FIELD, name,
                score, CUSTOMER, null, new FieldId(id), null, null, null, List.of());
    }
}
