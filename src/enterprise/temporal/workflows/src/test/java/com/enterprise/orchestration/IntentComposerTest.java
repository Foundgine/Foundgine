package com.enterprise.orchestration;

import static org.junit.jupiter.api.Assertions.*;

import com.enterprise.orchestration.semantic.ComposedVocabulary;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IntentComposerTest {
    private final IntentComposer composer = new IntentComposer(ComposedVocabulary.load());

    private static InboundIntent.Item item(String id, String domain, String entity, Map<String, Object> where, Integer take) {
        var field = entity.equals("Customer") ? "Name" : "Status";
        return new InboundIntent.Item(id, domain, entity, List.of(field), where, take);
    }

    private static InboundIntent.Request request(InboundIntent.Item... items) {
        return new InboundIntent.Request(1, "t1", "c1", List.of(items));
    }

    private String rejection(InboundIntent.Item... items) {
        return assertThrows(IntentComposer.ComposeException.class, () -> composer.compose(request(items))).getMessage();
    }

    private final InboundIntent.Item customer = item("customer", "crm", "Customer", Map.of("Id", 1), null);
    private final InboundIntent.Item account = item("account", "erp", "Customer", null, null);
    private final InboundIntent.Item orders = item("orders", "erp", "SalesOrder", Map.of("Status", "Open"), null);

    @Test void theContractExampleComposesInAnyOrderFromTheLinks() throws Exception {
        var example = new ObjectMapper().readValue(
                new java.io.File("../../contracts/examples/inbound-intent.v1.json"), InboundIntent.Request.class);
        var plan = composer.compose(example);
        var waves = IntentStitcher.waves(plan, java.util.Set.of("crm", "erp")).stream()
                .map(w -> w.stream().map(OpenIntent.Fragment::id).toList()).toList();
        assertEquals(List.of(List.of("customer"), List.of("account"), List.of("orders"), List.of("shipments")), waves);
        var accountIntent = plan.fragments().get(3).intent();
        assertEquals(Map.of("$map", Map.of("from", "customer.rows", "field", "Id")),
                ((Map<?, ?>) accountIntent.get("where")).get("CrmCustomerId"));
        // The join key is added to the parent's select, and a parent is capped at the list limit.
        assertEquals(List.of("Name", "ErpCustomerId"), accountIntent.get("select"));
        assertEquals(50, accountIntent.get("take"));
        assertEquals(100, plan.fragments().get(0).intent().get("take"));
    }

    @Test void aMissingStepIsNamedNotAdded() {
        assertTrue(rejection(customer, orders).contains("Also request: erp.Customer"));
    }

    @Test void unrelatedIntentsAreRejected() {
        assertTrue(rejection(customer, new InboundIntent.Item("contact", "crm", "Contact", List.of("Email"), null, null))
                .contains("No declared link"));
    }

    @Test void twoPossibleParentsAreRejected() {
        var second = item("account-b", "erp", "Customer", null, null);
        assertTrue(rejection(customer, account, second, orders).contains("more than one way"));
    }

    @Test void callerCannotOverrideTheLinkOrTheTenantOrExceedTheListLimit() {
        assertTrue(rejection(customer, item("account", "erp", "Customer", Map.of("CrmCustomerId", 9), null)).contains("sets it"));
        assertTrue(rejection(item("orders", "erp", "SalesOrder", Map.of("TenantId", "other"), null)).contains("tenant"));
        assertTrue(rejection(customer, item("account", "erp", "Customer", null, 51), orders).contains("at most 50"));
    }

    @Test void unknownThingsAreRejected() {
        assertTrue(rejection(item("x", "finance", "Ledger", null, null)).contains("unregistered domain"));
        assertTrue(rejection(item("x", "erp", "Nope", null, null)).contains("not a readable entity"));
        assertTrue(rejection(item("x", "erp", "SalesOrder", Map.of("CorrelationId", "a"), null)).contains("unknown field"));
        assertTrue(rejection(item("x", "erp", "SalesOrder", Map.of("Status", "Lost"), null)).contains("must be one of"));
        assertTrue(rejection(item("x", "erp", "SalesOrder", Map.of("Total", Map.of("$map", 1)), null)).contains("scalars"));
    }

    @Test void callerTextStartingWithADollarStaysLiteral() {
        var plan = composer.compose(request(item("customer", "crm", "Customer", Map.of("Name", "$in.secret"), null)));
        var bound = IntentStitcher.bind(plan.fragments().get(0).intent(), Map.of("in", Map.of()));
        assertEquals("$in.secret", ((Map<?, ?>) bound.get("where")).get("Name"));
    }

    @Test void anEmptyOrAllNullFanOutIsDetected() {
        var intent = Map.of("where", Map.of("Id", Map.of("$map", Map.of("from", "p.rows", "field", "K"))));
        var nullRow = new java.util.HashMap<String, Object>();
        nullRow.put("K", null);
        assertTrue(IntentStitcher.hasEmptyFanOut(intent, Map.of("p", Map.of("rows", List.of()))));
        assertTrue(IntentStitcher.hasEmptyFanOut(intent, Map.of("p", Map.of("rows", List.of(nullRow)))));
        assertFalse(IntentStitcher.hasEmptyFanOut(intent, Map.of("p", Map.of("rows", List.of(Map.of("K", 1))))));
    }
}
