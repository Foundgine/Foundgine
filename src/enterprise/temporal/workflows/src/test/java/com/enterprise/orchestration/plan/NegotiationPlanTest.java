package com.enterprise.orchestration.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.enterprise.orchestration.NegotiationHooks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Parity check for the native BotNegotiationWorkflow plan: the generated IR runs on the interpreter with the real
 * {@link NegotiationHooks} (so the real {@code NegotiationRules}) and a scripted bot runtime. The scenarios mirror
 * BotNegotiationWorkflowTest, which exercises the handwritten workflow in Temporal's test environment.
 */
class NegotiationPlanTest {
    private static final String BRIEF = "{\"note\":\"\",\"lines\":[{\"sku\":\"SKU-1\",\"quantity\":120,\"minQuantity\":80,\"maxUnitPrice\":95.00}]}";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> plan() throws Exception {
        var ir = Json.parseObject(Files.readString(Path.of("../../generated/workflow-ir.v1.json")));
        for (var w : (List<Object>) ir.get("workflows"))
            if ("BotNegotiationWorkflow".equals(((Map<String, Object>) w).get("name"))) return (Map<String, Object>) w;
        throw new AssertionError("BotNegotiationWorkflow is not a native plan");
    }

    private static Object start(int maxTurns) {
        return Json.parse("{\"schemaVersion\":1,\"tenantId\":\"acme\",\"correlationId\":\"corr\",\"negotiationId\":\"neg-1\","
                + "\"crmCustomerId\":42,\"maxTurns\":" + maxTurns + ",\"brief\":" + BRIEF + "}");
    }

    private static String msg(String from, int turn, String intent, String text, String lines) {
        return "{\"result\":{\"schemaVersion\":1,\"from\":\"" + from + "\",\"turn\":" + turn + ",\"intent\":\"" + intent
                + "\",\"lines\":" + lines + ",\"message\":\"" + text + "\"}}";
    }

    @SuppressWarnings("unchecked")
    private static SimulatedRuntime bots(String sales, String fulfilment) {
        return new SimulatedRuntime((Map<String, Object>) Json.parse(
                "{\"crm.sales-bot.take-turn\":[" + sales + "],\"erp.fulfilment-bot.take-turn\":[" + fulfilment + "]}"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) { return (Map<String, Object>) o; }

    @Test void the_bots_converge_on_a_counter_offer() throws Exception {
        var l90 = "[{\"sku\":\"SKU-1\",\"quantity\":100,\"unitPrice\":90.00}]";
        var rt = bots(msg("sales", 1, "Propose", "opening", "[{\"sku\":\"SKU-1\",\"quantity\":120,\"unitPrice\":85.00}]") + ","
                + msg("sales", 3, "Accept", "ok", l90), msg("fulfilment", 2, "Counter", "only 100, floor 90", l90));
        var interp = new PlanInterpreter(plan(), rt, new NegotiationHooks());
        var result = asMap(interp.run(start(6)));
        assertEquals("Agreed", result.get("status"));
        assertEquals(java.math.BigDecimal.valueOf(3), result.get("turns"));
        assertTrue(Values.valueEquals(new java.math.BigDecimal("9000.00"), result.get("total")));
        assertEquals(3, ((List<?>) result.get("transcript")).size());
        assertEquals("Agreed", interp.status());
    }

    @Test void the_customers_limits_reach_the_sales_bot_only() throws Exception {
        var rt = bots(msg("sales", 1, "Propose", "open", "[{\"sku\":\"SKU-1\",\"quantity\":120,\"unitPrice\":85.00}]") + ","
                + msg("sales", 3, "Decline", "stop", "[]"), msg("fulfilment", 2, "Counter", "x", "[{\"sku\":\"SKU-1\",\"quantity\":100,\"unitPrice\":90.00}]"));
        new PlanInterpreter(plan(), rt, new NegotiationHooks()).run(start(6));
        var sales = rt.calls.stream().filter(c -> "crm.sales-bot.take-turn".equals(c.get("name"))).toList();
        var fulfilment = rt.calls.stream().filter(c -> "erp.fulfilment-bot.take-turn".equals(c.get("name"))).toList();
        assertTrue(!sales.isEmpty() && sales.stream().allMatch(c -> asMap(c.get("input")).get("brief") != null));
        assertTrue(!fulfilment.isEmpty() && fulfilment.stream().allMatch(c -> asMap(c.get("input")).get("brief") == null));
    }

    @Test void a_decline_ends_the_negotiation_with_the_reason() throws Exception {
        var rt = bots(msg("sales", 1, "Propose", "open", "[{\"sku\":\"SKU-9\",\"quantity\":5,\"unitPrice\":10.00}]"),
                msg("fulfilment", 2, "Decline", "SKU-9 is discontinued", "[]"));
        var result = asMap(new PlanInterpreter(plan(), rt, new NegotiationHooks()).run(start(6)));
        assertEquals("Declined", result.get("status"));
        assertEquals("SKU-9 is discontinued", result.get("reason"));
        assertTrue(((List<?>) result.get("lines")).isEmpty());
    }

    @Test void endless_countering_is_cut_off_at_max_turns() throws Exception {
        // The scripted bots answer fixed turn numbers, so script one answer per turn.
        var sales = new StringBuilder();
        var fulfilment = new StringBuilder();
        var offer = "[{\"sku\":\"SKU-1\",\"quantity\":120,\"unitPrice\":85.00}]";
        for (int turn = 1; turn <= 6; turn++) {
            var sb = turn % 2 == 1 ? sales : fulfilment;
            if (sb.length() > 0) sb.append(',');
            sb.append(msg(turn % 2 == 1 ? "sales" : "fulfilment", turn, turn == 1 ? "Propose" : "Counter", "again", offer));
        }
        var rt = bots(sales.toString(), fulfilment.toString());
        var result = asMap(new PlanInterpreter(plan(), rt, new NegotiationHooks()).run(start(6)));
        assertEquals("Exhausted", result.get("status"));
        assertEquals(java.math.BigDecimal.valueOf(6), result.get("turns"));
    }

    @Test void a_bot_that_breaks_the_protocol_fails_the_workflow() throws Exception {
        // Turn 1 answered by the wrong speaker.
        var rt = bots(msg("fulfilment", 1, "Propose", "oops", "[{\"sku\":\"SKU-1\",\"quantity\":1,\"unitPrice\":1.00}]"), msg("fulfilment", 2, "Decline", "n/a", "[]"));
        var interp = new PlanInterpreter(plan(), rt, new NegotiationHooks());
        var f = assertThrows(PlanApplicationFailure.class, () -> interp.run(start(6)));
        assertEquals("ProtocolViolation", f.type());
        assertEquals("Failed", interp.status());
        assertEquals(1, rt.calls.size());
    }

    @Test void an_invalid_start_request_is_rejected_before_any_bot_runs() throws Exception {
        var rt = bots(msg("sales", 1, "Propose", "x", "[]"), msg("fulfilment", 2, "Decline", "x", "[]"));
        var f = assertThrows(PlanApplicationFailure.class, () -> new PlanInterpreter(plan(), rt, new NegotiationHooks()).run(start(1)));
        assertEquals("ValidationFailed", f.type());
        assertTrue(rt.calls.isEmpty());
    }

    @Test void the_hooks_reject_unknown_names() {
        assertThrows(PlanError.class, () -> new NegotiationHooks().call("negotiation.nope", null));
        assertNull(new NegotiationHooks().call("negotiation.outcome",
                Json.parse("{\"history\":[{\"schemaVersion\":1,\"from\":\"sales\",\"turn\":1,\"intent\":\"Propose\",\"lines\":[],\"message\":\"\"}],\"maxTurns\":6}")));
    }
}
