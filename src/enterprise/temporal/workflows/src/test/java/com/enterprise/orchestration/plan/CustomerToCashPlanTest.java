package com.enterprise.orchestration.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.enterprise.orchestration.CustomerToCashHooks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * Parity check for the native CustomerToCashWorkflow plan: the generated IR runs on the interpreter with the real
 * {@link CustomerToCashHooks}. The scenarios mirror CustomerToCashWorkflowTests (C#, Temporal time-skipping server), which
 * exercises the handwritten workflow. Signals are delivered as the C# test sends them, at the points a wait would let them in.
 */
class CustomerToCashPlanTest {
    private static final String START = "{\"schemaVersion\":1,\"tenantId\":\"acme\",\"quoteId\":7,\"opportunityId\":3,\"crmCustomerId\":42,"
            + "\"correlationId\":\"corr-7\",\"approvalRequired\":%s,\"quote\":{\"schemaVersion\":1,\"tenantId\":\"acme\",\"quoteId\":7,"
            + "\"opportunityId\":3,\"crmCustomerId\":42,\"erpCustomerId\":\"%s\",\"correlationId\":\"corr-7\",\"total\":200.00,"
            + "\"lines\":[{\"sku\":\"SKU-1\",\"description\":\"Widget\",\"quantity\":2,\"unitPrice\":100.00}]}}";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> plan() throws Exception {
        var ir = Json.parseObject(Files.readString(Path.of("../../generated/workflow-ir.v1.json")));
        for (var w : (List<Object>) ir.get("workflows"))
            if ("CustomerToCashWorkflow".equals(((Map<String, Object>) w).get("name"))) return (Map<String, Object>) w;
        throw new AssertionError("CustomerToCashWorkflow is not a native plan");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) { return (Map<String, Object>) o; }

    private static Object start(boolean approval, String erpCustomer) { return Json.parse(String.format(START, approval, erpCustomer)); }

    private static Object ship(String status, int version, String tenant) {
        return Json.parse("{\"tenantId\":\"" + tenant + "\",\"erpOrderId\":\"SO-5001\",\"erpShipmentId\":\"SHP-0001\",\"status\":\"" + status
                + "\",\"carrier\":\"NZ Post\",\"trackingNumber\":\"TRK-100\",\"version\":" + version + "}");
    }

    private static Object invoice(String status, int version) {
        return Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpInvoiceId\":\"INV-0001\",\"number\":\"2026-0001\",\"total\":200.00,"
                + "\"status\":\"" + status + "\",\"issuedAt\":\"2026-11-13T01:00:00Z\",\"dueAt\":null,\"version\":" + version + "}");
    }

    private static Object payment(String status, int version) {
        return Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpInvoiceId\":\"INV-0001\",\"erpPaymentId\":\"PAY-0001\","
                + "\"amount\":200.00,\"status\":\"" + status + "\",\"version\":" + version + "}");
    }

    /** The fake Java child and CRM activity of the C# test; time-skipping makes an unmet approval wait time out at once. */
    private static final class World implements PlanRuntime {
        static final String FAILING = "ERP-FAIL";
        final List<Map<String, Object>> crmCalls = new ArrayList<>();
        final String refuseWith;
        final List<Runnable> atWait = new ArrayList<>();
        final List<String> waits = new ArrayList<>();
        boolean childStarted;
        String childId;

        World(String refuseWith) { this.refuseWith = refuseWith; }

        public Object executeActivity(ActivityCall c) {
            crmCalls.add(asMap(c.input()));
            if (refuseWith != null) throw new PlanFailure(PlanFailure.Kind.ACTIVITY, refuseWith, "refused"); // non-retryable by the plan's policy
            return null;
        }

        public Object executeChild(ChildCall c) {
            childStarted = true;
            childId = c.workflowId();
            var quote = asMap(c.input());
            var out = new LinkedHashMap<String, Object>();
            boolean fail = World.FAILING.equals(quote.get("erpCustomerId"));
            out.put("status", fail ? "Failed" : "Completed");
            out.put("erpOrderId", fail ? "" : "SO-5001");
            out.put("reason", fail ? "Insufficient stock for SKU-1." : "");
            return out;
        }

        public boolean await(long timeoutMs, BooleanSupplier condition) {
            for (var d : new ArrayList<>(atWait)) d.run();
            atWait.clear();
            var ok = condition.getAsBoolean();
            waits.add(ok ? "satisfied" : "timeout");
            return ok;
        }

        public void parallel(List<Runnable> branches) { branches.forEach(Runnable::run); }
    }

    @Test void the_full_journey_completes_when_everything_is_delivered_paid_and_reconciled() throws Exception {
        var w = new World(null);
        var i = new PlanInterpreter(plan(), w, new CustomerToCashHooks());
        i.signal("shipment", ship("Packed", 1, "acme"));
        i.signal("shipment", ship("Delivered", 2, "acme"));
        i.signal("invoice", invoice("Issued", 1));
        i.signal("invoice", invoice("Paid", 2));
        i.signal("payment", payment("Reconciled", 1));
        var r = asMap(i.run(start(false, "ERP-9001")));
        assertEquals("Completed", r.get("status"));
        assertEquals("SO-5001", r.get("erpOrderId"));
        assertEquals("QuoteToOrder:acme:7", r.get("javaWorkflowId"));
        assertTrue(w.crmCalls.isEmpty());
        assertEquals("Completed", i.status());
    }

    @Test void duplicate_and_stale_versions_are_ignored_so_the_newest_fact_wins() throws Exception {
        var i = new PlanInterpreter(plan(), new World(null), new CustomerToCashHooks());
        i.signal("shipment", ship("Delivered", 2, "acme"));
        i.signal("shipment", ship("Packed", 1, "acme"));    // stale: must not regress to Packed
        i.signal("shipment", ship("Delivered", 2, "acme")); // duplicate
        i.signal("invoice", invoice("Paid", 2));
        i.signal("invoice", invoice("Issued", 1));          // stale
        i.signal("payment", payment("Reconciled", 2));
        assertEquals("Completed", asMap(i.run(start(false, "ERP-9001"))).get("status"));
    }

    @Test void an_unreconciled_payment_does_not_complete_the_journey_until_it_is_reconciled() throws Exception {
        var w = new World(null);
        var i = new PlanInterpreter(plan(), w, new CustomerToCashHooks());
        i.signal("shipment", ship("Delivered", 1, "acme"));
        i.signal("invoice", invoice("Paid", 1));
        i.signal("payment", payment("Received", 1)); // not yet reconciled
        w.atWait.add(() -> i.signal("payment", payment("Reconciled", 2)));
        assertEquals("Completed", asMap(i.run(start(false, "ERP-9001"))).get("status"));
        assertEquals(List.of("satisfied"), w.waits); // it did wait: the three queued events alone were not enough
    }

    @Test void a_rejected_approval_reports_the_reason_and_never_starts_the_child() throws Exception {
        var w = new World(null);
        var i = new PlanInterpreter(plan(), w, new CustomerToCashHooks());
        i.signal("approval", Json.parse("{\"approved\":false,\"decidedBy\":\"boss\",\"reason\":\"Over budget.\"}"));
        var r = asMap(i.run(start(true, "ERP-9001")));
        assertEquals("Rejected", r.get("status"));
        assertEquals("Over budget.", r.get("reason"));
        assertEquals("", r.get("javaWorkflowId"));
        assertEquals(1, w.crmCalls.size());
        assertEquals("Over budget.", w.crmCalls.get(0).get("reason"));
        assertTrue(!w.childStarted);
    }

    @Test void an_approval_that_never_arrives_expires() throws Exception {
        var w = new World(null);
        var r = asMap(new PlanInterpreter(plan(), w, new CustomerToCashHooks()).run(start(true, "ERP-9001")));
        assertEquals("Expired", r.get("status"));
        assertEquals(1, w.crmCalls.size());
        assertEquals(List.of("timeout"), w.waits);
    }

    @Test void a_java_failure_is_reported_to_the_crm_and_returned_as_a_business_result() throws Exception {
        var w = new World(null);
        var r = asMap(new PlanInterpreter(plan(), w, new CustomerToCashHooks()).run(start(false, World.FAILING)));
        assertEquals("Failed", r.get("status"));
        assertEquals("Insufficient stock for SKU-1.", r.get("reason"));
        assertEquals("Insufficient stock for SKU-1.", w.crmCalls.get(0).get("reason"));
        assertEquals(1, w.crmCalls.size());
    }

    @Test void a_permanent_crm_refusal_does_not_hide_the_real_outcome_or_fail_the_parent() throws Exception {
        for (var refusal : List.of("CrmConflictException", "CrmNotFoundException", "CrmValidationException")) {
            var w = new World(refusal);
            var r = asMap(new PlanInterpreter(plan(), w, new CustomerToCashHooks()).run(start(false, World.FAILING)));
            assertEquals("Failed", r.get("status"));
            assertEquals(1, w.crmCalls.size());
        }
    }

    @Test void an_event_for_another_tenant_fails_the_workflow_with_a_non_retryable_error() throws Exception {
        var i = new PlanInterpreter(plan(), new World(null), new CustomerToCashHooks());
        i.signal("shipment", ship("Packed", 1, "other"));
        var e = assertThrows(PlanApplicationFailure.class, () -> i.run(start(false, "ERP-9001")));
        assertEquals("InvalidFulfilmentEvent", e.type());
    }

    @Test void an_unsupported_contract_version_is_rejected_up_front() throws Exception {
        var w = new World(null);
        var e = assertThrows(PlanApplicationFailure.class,
                () -> new PlanInterpreter(plan(), w, new CustomerToCashHooks()).run(Json.parse(String.format(START, false, "ERP-9001").replaceFirst("\"schemaVersion\":1", "\"schemaVersion\":2"))));
        assertEquals("InvalidCustomerToCashContract", e.type());
        assertTrue(!w.childStarted);
    }

    @Test void signals_missing_an_id_or_a_version_are_dropped_like_the_c_sharp_handlers_do() throws Exception {
        var i = new PlanInterpreter(plan(), new World(null), new CustomerToCashHooks());
        i.signal("shipment", Json.parse("{\"tenantId\":\"other\",\"erpOrderId\":\"x\",\"erpShipmentId\":\"\",\"status\":\"Packed\",\"version\":1}"));
        i.signal("payment", Json.parse("{\"tenantId\":\"other\",\"erpOrderId\":\"x\",\"erpInvoiceId\":\"I\",\"erpPaymentId\":\"P\",\"amount\":1,\"status\":\"Received\",\"version\":0}"));
        i.signal("shipment", ship("Delivered", 1, "acme"));
        i.signal("invoice", invoice("Paid", 1));
        i.signal("payment", payment("Reconciled", 1));
        // The dropped signals (wrong tenant would have failed the run) never reached the queue.
        assertEquals("Completed", asMap(i.run(start(false, "ERP-9001"))).get("status"));
    }

    @Test void an_invalid_event_body_fails_even_when_its_tenant_and_order_match() throws Exception {
        var i = new PlanInterpreter(plan(), new World(null), new CustomerToCashHooks());
        i.signal("shipment", ship("Teleported", 1, "acme"));
        var e = assertThrows(PlanApplicationFailure.class, () -> i.run(start(false, "ERP-9001")));
        assertEquals("InvalidFulfilmentEvent", e.type());
        assertTrue(e.getMessage().contains("Shipment event fields or status are invalid"));
    }
}
