package com.enterprise.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IntentStitcherTest {
    private static final Set<String> DOMAINS = Set.of("erp", "crm");

    private static OpenIntent.Fragment f(String id, String domain, List<String> after, Map<String, Object> intent) {
        return new OpenIntent.Fragment(id, domain, after, intent);
    }

    private static OpenIntent.Plan plan(OpenIntent.Fragment... fragments) {
        return new OpenIntent.Plan(1, "t1", "c1", Map.of("quoteId", 7), List.of(fragments));
    }

    private static List<List<String>> ids(List<List<OpenIntent.Fragment>> waves) {
        var out = new ArrayList<List<String>>();
        for (var w : waves) out.add(w.stream().map(OpenIntent.Fragment::id).toList());
        return out;
    }

    private static String message(Runnable r) {
        return assertThrows(IntentStitcher.StitchException.class, r::run).getMessage();
    }

    @Test void independentFragmentsShareAWaveAndDependentOnesFollow() {
        var p = plan(
                f("erp-order", "erp", List.of(), Map.of("read", "SalesOrder", "quote", "$in.quoteId")),
                f("crm-quote", "crm", List.of(), Map.of("read", "Quote", "id", "$in.quoteId")),
                f("erp-ship", "erp", List.of("erp-order"), Map.of("read", "Shipment", "order", "$erp-order.id")));
        assertEquals(List.of(List.of("erp-order", "crm-quote"), List.of("erp-ship")), ids(IntentStitcher.waves(p, DOMAINS)));
    }

    @Test void bindsInputAndEarlierResultsIncludingListIndexes() {
        var scope = new HashMap<String, Object>();
        scope.put("in", Map.of("quoteId", 7));
        scope.put("erp-order", Map.of("id", "SO-1", "lines", List.of(Map.of("sku", "A"), Map.of("sku", "B"))));
        var bound = IntentStitcher.bind(Map.of(
                "quote", "$in.quoteId",
                "order", "$erp-order.id",
                "where", List.of("$erp-order.lines.1.sku", "literal")), scope);
        assertEquals(7, bound.get("quote"));
        assertEquals("SO-1", bound.get("order"));
        assertEquals(List.of("B", "literal"), bound.get("where"));
    }

    @Test void bindingKeepsStructureAndDoesNotChangeTheOriginal() {
        var original = new HashMap<String, Object>();
        original.put("id", "$in.quoteId");
        var bound = IntentStitcher.bind(original, Map.of("in", Map.of("quoteId", "x")));
        assertEquals("x", bound.get("id"));
        assertEquals("$in.quoteId", original.get("id"));
    }

    @Test void aBoundValueIsNeverReinterpretedAsABinding() {
        var scope = Map.<String, Object>of("in", Map.of("name", "$in.secret"), "x", 1);
        var bound = IntentStitcher.bind(Map.of("v", "$in.name"), scope);
        assertEquals("$in.secret", bound.get("v"));
    }

    @Test void doubleDollarIsALiteralAndOnlyWholeValuesBind() {
        var scope = Map.<String, Object>of("in", Map.of("a", 1));
        var bound = IntentStitcher.bind(Map.of("price", "$$5", "text", "cost $in.a", "plain", "x"), scope);
        assertEquals("$5", bound.get("price"));
        assertEquals("cost $in.a", bound.get("text"));
        assertEquals("x", bound.get("plain"));
    }

    @Test void missingBindingTargetsFailClearly() {
        var scope = Map.<String, Object>of("in", Map.of("a", 1));
        assertTrue(message(() -> IntentStitcher.bind(Map.of("v", "$nope.x"), scope)).contains("no result"));
        assertTrue(message(() -> IntentStitcher.bind(Map.of("v", "$in.b"), scope)).contains("no 'b'"));
        assertTrue(message(() -> IntentStitcher.bind(Map.of("v", "$in.a.b"), scope)).contains("scalar"));
    }

    @Test void listIndexErrorsAreReported() {
        var scope = Map.<String, Object>of("r", Map.of("rows", List.of(1)));
        assertTrue(message(() -> IntentStitcher.bind(Map.of("v", "$r.rows.5"), scope)).contains("out of range"));
        assertTrue(message(() -> IntentStitcher.bind(Map.of("v", "$r.rows.x"), scope)).contains("not an index"));
    }

    @Test void rejectsACycle() {
        var p = plan(
                f("a", "erp", List.of("b"), Map.of("read", "X")),
                f("b", "crm", List.of("a"), Map.of("read", "Y")));
        assertTrue(message(() -> IntentStitcher.waves(p, DOMAINS)).contains("cycle"));
    }

    @Test void rejectsBindingToAFragmentNotListedInAfter() {
        var p = plan(
                f("a", "erp", List.of(), Map.of("read", "X")),
                f("b", "crm", List.of(), Map.of("read", "Y", "id", "$a.id")));
        assertTrue(message(() -> IntentStitcher.waves(p, DOMAINS)).contains("without listing it in 'after'"));
    }

    @Test void rejectsUnknownDomainsDuplicateIdsReservedIdsAndBadReferences() {
        assertTrue(message(() -> IntentStitcher.waves(plan(f("a", "evil", List.of(), Map.of("r", 1))), DOMAINS))
                .contains("unregistered domain"));
        assertTrue(message(() -> IntentStitcher.waves(plan(
                f("a", "erp", List.of(), Map.of("r", 1)), f("a", "crm", List.of(), Map.of("r", 1))), DOMAINS))
                .contains("Duplicate"));
        assertTrue(message(() -> IntentStitcher.waves(plan(f("in", "erp", List.of(), Map.of("r", 1))), DOMAINS))
                .contains("reserved"));
        assertTrue(message(() -> IntentStitcher.waves(plan(f("Bad_Id", "erp", List.of(), Map.of("r", 1))), DOMAINS))
                .contains("Invalid fragment id"));
        assertTrue(message(() -> IntentStitcher.waves(plan(f("a", "erp", List.of("a"), Map.of("r", 1))), DOMAINS))
                .contains("itself"));
        assertTrue(message(() -> IntentStitcher.waves(plan(f("a", "erp", List.of("ghost"), Map.of("r", 1))), DOMAINS))
                .contains("unknown fragment"));
        assertTrue(message(() -> IntentStitcher.waves(plan(f("a", "erp", List.of(), Map.of())), DOMAINS))
                .contains("no intent"));
    }

    @Test void rejectsEmptyAndOversizedPlans() {
        assertTrue(message(() -> IntentStitcher.waves(null, DOMAINS)).contains("no fragments"));
        assertTrue(message(() -> IntentStitcher.waves(plan(), DOMAINS)).contains("no fragments"));
        var many = new ArrayList<OpenIntent.Fragment>();
        for (int i = 0; i <= IntentStitcher.MAX_FRAGMENTS; i++) many.add(f("f" + i, "erp", List.of(), Map.of("r", i)));
        var big = new OpenIntent.Plan(1, "t", "c", Map.of(), many);
        assertTrue(message(() -> IntentStitcher.waves(big, DOMAINS)).contains("more than"));
    }

    @Test void mapBindingCollectsValuesForCrossDomainFanOut() {
        var source = Map.<String,Object>of("rows", List.of(
                Map.of("ErpOrderId", "O-1"), Map.of("ErpOrderId", "O-2")));
        var intent = Map.<String,Object>of("where", Map.of("ErpOrderId",
                Map.of("$map", Map.of("from", "orders.rows", "field", "ErpOrderId"))));
        var bound = IntentStitcher.bind(intent, Map.<String,Object>of("orders", source));
        assertEquals(List.of("O-1", "O-2"), ((Map<?,?>) bound.get("where")).get("ErpOrderId"));
    }

    @Test void mapBindingUsesNonMatchingSentinelForEmptyFanOut() {
        var intent = Map.<String,Object>of("where", Map.of("ErpOrderId",
                Map.of("$map", Map.of("from", "orders.rows", "field", "ErpOrderId"))));
        var bound = IntentStitcher.bind(intent, Map.<String,Object>of("orders", Map.of("rows", List.of())));
        assertEquals(List.of("__foundgine_empty_result__"), ((Map<?,?>) bound.get("where")).get("ErpOrderId"));
    }


    @Test void singleBindingFailsClosedForAmbiguousOrMissingRows() {
        var intent = Map.<String,Object>of("where", Map.of("CrmCustomerId",
                Map.of("$single", Map.of("from", "customer.rows", "field", "Id"))));
        var scope = Map.<String,Object>of("customer", Map.of("rows", List.of(Map.of("Id", 1), Map.of("Id", 2))));
        assertTrue(message(() -> IntentStitcher.bind(intent, scope)).contains("exactly one row"));
    }

}
