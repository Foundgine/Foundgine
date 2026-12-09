package com.enterprise.orchestration.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * In-process end-to-end proof of the C# parent -> Java child hand-off. Both sides run from their generated IR: the CRM-owned
 * CustomerToCashWorkflow (the parent, with the real cash.* hooks) starts the ERP-owned QuoteToOrderWorkflow (the child) through a
 * runtime that routes a child call to the plan registered under that workflow name and task queue, exactly as Temporal routes by
 * type and queue. The ERP and CRM activities are fakes that share one CRM, so the whole journey (approval, order, compensation,
 * failure reporting, fulfilment events, completion) is observable end to end. What this does not prove is Temporal itself
 * (retries, history, cancellation); see docs/workflow-execution-contract.md.
 */
class CustomerToCashE2ETest {
    private static final String QUOTE = "{\"schemaVersion\":1,\"tenantId\":\"acme\",\"quoteId\":7,\"opportunityId\":3,\"crmCustomerId\":42,"
            + "\"erpCustomerId\":\"%s\",\"correlationId\":\"corr-7\",\"total\":200.00,"
            + "\"lines\":[{\"sku\":\"SKU-1\",\"description\":\"Widget\",\"quantity\":2,\"unitPrice\":100.00}]}";

    @SuppressWarnings("unchecked")
    private static Map<String, Object> plan(String name) throws Exception {
        var ir = Json.parseObject(Files.readString(Path.of("../../generated/workflow-ir.v1.json")));
        for (var w : (List<Object>) ir.get("workflows"))
            if (name.equals(((Map<String, Object>) w).get("name"))) return (Map<String, Object>) w;
        throw new AssertionError(name + " is not a native plan");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) { return (Map<String, Object>) o; }

    /** One CRM and one ERP shared by the parent and the child; every activity either side runs lands here. */
    private static final class Backend {
        final List<String> log = new ArrayList<>();
        final List<Map<String, Object>> markFailed = new ArrayList<>();
        String erpFailure;   // erp.create-order-with-reservation refuses with InsufficientStock
        String crmRefusal;   // crm.record-erp-order refuses permanently
        boolean erpCancelled;
        Object erpInput;     // what the Java order activity received

        Object run(PlanRuntime.ActivityCall c) {
            log.add(c.taskQueue() + ":" + c.name());
            var in = c.input() instanceof Map<?, ?> ? asMap(c.input()) : Map.<String, Object>of();
            switch (c.name()) {
                case "erp.create-order-with-reservation":
                    erpInput = c.input();
                    if (erpFailure != null) throw new PlanFailure(PlanFailure.Kind.ACTIVITY, "InsufficientStock", erpFailure);
                    return new LinkedHashMap<>(Map.of("erpOrderId", "SO-5001", "created", true));
                case "crm.record-erp-order":
                    if (crmRefusal != null) throw new PlanFailure(PlanFailure.Kind.ACTIVITY, "CrmConflictException", crmRefusal);
                    return null;
                case "erp.cancel-order": erpCancelled = true; return null;
                case "crm.mark-order-failed": markFailed.add(in); return null;
                default: throw new PlanError("unexpected activity " + c.name());
            }
        }
    }

    /** Runtime of the child workflow: no waits, activities go to the shared backend. */
    private static final class ChildRuntime implements PlanRuntime {
        final Backend backend;
        ChildRuntime(Backend b) { backend = b; }
        public Object executeActivity(ActivityCall c) { return backend.run(c); }
        public Object executeChild(ChildCall c) { throw new PlanError("the Java order workflow starts no child"); }
        public boolean await(long timeoutMs, BooleanSupplier condition) { throw new PlanError("the Java order workflow does not wait"); }
        public void parallel(List<Runnable> branches) { branches.forEach(Runnable::run); }
    }

    /** Runtime of the parent: child calls are routed by workflow type and task queue to the registered plan. */
    private static final class ParentRuntime implements PlanRuntime {
        final Backend backend;
        final Map<String, Map<String, Object>> registry = new LinkedHashMap<>(); // "<queue>/<type>" -> plan
        final Map<Integer, Runnable> atWait = new LinkedHashMap<>(); // wait number (0-based) -> delivery at that wait
        final List<String> children = new ArrayList<>();
        final List<String> waits = new ArrayList<>();

        ParentRuntime(Backend b) { backend = b; }

        public Object executeActivity(ActivityCall c) { return backend.run(c); }

        public Object executeChild(ChildCall c) {
            var target = registry.get(c.taskQueue() + "/" + c.workflow());
            if (target == null) throw new PlanFailure(PlanFailure.Kind.CHILD, "NoWorker", "no worker on " + c.taskQueue() + " for " + c.workflow());
            children.add(c.workflowId() + " " + c.parentClosePolicy() + " " + c.idReusePolicy());
            try {
                return new PlanInterpreter(target, new ChildRuntime(backend), PlanHooks.NONE).run(c.input());
            } catch (PlanApplicationFailure f) {
                throw new PlanFailure(PlanFailure.Kind.CHILD, f.type(), f.getMessage());
            }
        }

        public boolean await(long timeoutMs, BooleanSupplier condition) {
            var delivery = atWait.remove(waits.size());
            if (delivery != null) delivery.run();
            var ok = condition.getAsBoolean();
            waits.add((ok ? "satisfied:" : "timeout:") + timeoutMs);
            return ok;
        }

        public void parallel(List<Runnable> branches) { branches.forEach(Runnable::run); }
    }

    private static final class Journey {
        final Backend backend = new Backend();
        final ParentRuntime runtime = new ParentRuntime(backend);
        final PlanInterpreter parent;

        Journey() throws Exception {
            // The parent starts the child on the Java orchestration queue; the registry is the Java worker's.
            runtime.registry.put("orchestration/QuoteToOrderWorkflow", plan("QuoteToOrderWorkflow"));
            parent = new PlanInterpreter(plan("CustomerToCashWorkflow"), runtime, new CustomerToCashHooks());
        }

        Object start(boolean approval, String erpCustomer) {
            var quote = String.format(QUOTE, erpCustomer);
            return Json.parse("{\"schemaVersion\":1,\"tenantId\":\"acme\",\"quoteId\":7,\"opportunityId\":3,\"crmCustomerId\":42,"
                    + "\"correlationId\":\"corr-7\",\"approvalRequired\":" + approval + ",\"quote\":" + quote + "}");
        }

        /** What the ERP outbox emits once the order exists: shipment, invoice and payment events for SO-5001. */
        void deliverFulfilment(String shipment, String invoice, String payment) {
            parent.signal("shipment", Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpShipmentId\":\"SHP-1\",\"status\":\"" + shipment + "\",\"carrier\":\"NZ Post\",\"trackingNumber\":\"T1\",\"version\":1}"));
            parent.signal("invoice", Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpInvoiceId\":\"INV-1\",\"number\":\"2026-1\",\"total\":200.00,\"status\":\"" + invoice + "\",\"issuedAt\":\"2026-11-13T01:00:00Z\",\"dueAt\":null,\"version\":1}"));
            parent.signal("payment", Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpInvoiceId\":\"INV-1\",\"erpPaymentId\":\"PAY-1\",\"amount\":200.00,\"status\":\"" + payment + "\",\"version\":1}"));
        }
    }

    @Test void the_whole_journey_runs_from_approval_through_the_java_order_to_cash() throws Exception {
        var j = new Journey();
        j.parent.signal("approval", Json.parse("{\"approved\":true,\"decidedBy\":\"boss\",\"reason\":\"\"}"));
        // Wait 0 is the approval (already decided); wait 1 is the fulfilment wait, reached only once the Java order exists.
        j.runtime.atWait.put(1, () -> j.deliverFulfilment("Delivered", "Paid", "Reconciled"));
        var r = asMap(j.parent.run(j.start(true, "ERP-9001")));
        assertEquals("Completed", r.get("status"));
        assertEquals("SO-5001", r.get("erpOrderId"));
        assertEquals("QuoteToOrder:acme:7", r.get("javaWorkflowId"));
        assertEquals(List.of("erp:erp.create-order-with-reservation", "crm:crm.record-erp-order"), j.backend.log);
        assertEquals(List.of("QuoteToOrder:acme:7 terminate rejectDuplicate"), j.runtime.children);
        assertEquals(List.of("satisfied:86400000", "satisfied:-1"), j.runtime.waits); // 24h approval wait, then the unbounded fulfilment wait
        assertTrue(j.backend.markFailed.isEmpty());
        assertEquals("Completed", j.parent.status());
    }

    @Test void insufficient_stock_is_reported_by_the_java_child_and_again_by_the_parent_and_the_parent_returns_the_reason() throws Exception {
        var j = new Journey();
        j.backend.erpFailure = "Insufficient stock for SKU-1.";
        var r = asMap(j.parent.run(j.start(false, "ERP-9001")));
        assertEquals("Failed", r.get("status"));
        assertEquals("Insufficient stock for SKU-1.", r.get("reason")); // the child's own business result, not a child failure
        assertEquals("QuoteToOrder:acme:7", r.get("javaWorkflowId"));
        // Both owners report; the CRM activity is idempotent (already OrderFailed is a no-op), so the duplicate is harmless.
        assertEquals(2, j.backend.markFailed.size());
        assertEquals("Insufficient stock for SKU-1.", j.backend.markFailed.get(0).get("reason"));
        assertEquals("Insufficient stock for SKU-1.", j.backend.markFailed.get(1).get("reason"));
        assertTrue(!j.backend.erpCancelled);
    }

    @Test void a_crm_rejection_cancels_the_erp_order_and_the_parent_reports_the_compensated_failure() throws Exception {
        var j = new Journey();
        j.backend.crmRefusal = "quote is not Accepted";
        var r = asMap(j.parent.run(j.start(false, "ERP-9001")));
        assertEquals("Failed", r.get("status"));
        assertTrue(j.backend.erpCancelled);
        assertTrue(String.valueOf(r.get("reason")).startsWith("CRM rejected the order (ERP order cancelled):"));
        assertEquals(List.of("erp:erp.create-order-with-reservation", "crm:crm.record-erp-order", "erp:erp.cancel-order", "crm:crm.mark-order-failed", "crm:crm.mark-order-failed"), j.backend.log);
    }

    @Test void a_missing_java_worker_fails_the_child_and_the_parent_returns_a_business_failure() throws Exception {
        var j = new Journey();
        j.runtime.registry.clear(); // nothing listens on the orchestration queue
        var r = asMap(j.parent.run(j.start(false, "ERP-9001")));
        assertEquals("Failed", r.get("status"));
        assertTrue(String.valueOf(r.get("reason")).startsWith("Java ERP order workflow failed:"));
        assertEquals(1, j.backend.markFailed.size());
    }

    @Test void a_rejected_approval_never_reaches_the_java_queue() throws Exception {
        var j = new Journey();
        j.parent.signal("approval", Json.parse("{\"approved\":false,\"decidedBy\":\"boss\",\"reason\":\"Over budget.\"}"));
        var r = asMap(j.parent.run(j.start(true, "ERP-9001")));
        assertEquals("Rejected", r.get("status"));
        assertTrue(j.runtime.children.isEmpty());
        assertTrue(j.backend.log.equals(List.of("crm:crm.mark-order-failed")));
    }

    @Test void the_child_input_is_the_quote_exactly_as_the_c_sharp_contract_defines_it() throws Exception {
        var j = new Journey();
        j.backend.erpFailure = "stop here";
        j.parent.run(j.start(false, "ERP-9001"));
        // The parent passed input.quote to the child and the Java plan handed it unchanged to the ERP activity.
        assertTrue(Values.valueEquals(j.backend.erpInput, Json.parse(String.format(QUOTE, "ERP-9001"))));
    }
}
