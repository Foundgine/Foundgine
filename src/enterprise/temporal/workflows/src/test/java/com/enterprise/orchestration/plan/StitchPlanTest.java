package com.enterprise.orchestration.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.enterprise.orchestration.fulfilment.OrderToCashWorkflowModel;
import com.enterprise.orchestration.fulfilment.StitchHooks;
import com.foundgine.workflow.StitchSession;
import com.foundgine.workflow.StitchSession.DomainReadResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Parity check for the native CustomerFulfilmentWorkflow plan: the generated IR runs on the interpreter with the real
 * {@link StitchHooks} (so the real StitchSession, model and vocabularies) and a scripted domain runtime. The scenarios mirror
 * CustomerFulfilmentWorkflowTest, which exercises the handwritten workflow in Temporal's test environment, and every result is
 * also compared with {@link #reference}, a line-for-line copy of the handwritten workflow's loop.
 */
class StitchPlanTest {
    @SuppressWarnings("unchecked")
    private static Map<String, Object> plan() throws Exception {
        var ir = Json.parseObject(Files.readString(Path.of("../../generated/workflow-ir.v1.json")));
        for (var w : (List<Object>) ir.get("workflows"))
            if ("CustomerFulfilmentWorkflow".equals(((Map<String, Object>) w).get("name"))) return (Map<String, Object>) w;
        throw new AssertionError("CustomerFulfilmentWorkflow is not a native plan");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) { return (Map<String, Object>) o; }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> rowsByEntity(String json) { return (Map<String, List<Object>>) (Map<?, ?>) Json.parseObject(json); }

    /** Answers each read by task queue and the entity named in its intent (two domains, as in the Temporal test); records every call. */
    private static final class Domain implements PlanRuntime {
        final List<ActivityCall> seen = new ArrayList<>();
        final Map<String, List<Object>> byEntity;
        final String failWith;
        boolean omitRows;
        int parallelBatches;

        Domain(Map<String, List<Object>> byEntity, String failWith) { this.byEntity = byEntity; this.failWith = failWith; }

        public Object executeActivity(ActivityCall call) {
            seen.add(call);
            if (failWith != null) throw new PlanFailure(PlanFailure.Kind.ACTIVITY, failWith, "not allowed");
            var data = new LinkedHashMap<String, Object>();
            if (omitRows) data.put("count", java.math.BigDecimal.ZERO);
            else {
                var rows = byEntity.getOrDefault(call.taskQueue() + ":" + asMap(asMap(call.input()).get("intent")).get("read"), List.of());
                data.put("count", java.math.BigDecimal.valueOf(rows.size()));
                data.put("rows", rows);
            }
            var out = new LinkedHashMap<String, Object>();
            out.put("data", data);
            return out;
        }
        public Object executeChild(ChildCall call) { throw new PlanError("no child workflows in this plan"); }
        public boolean await(long timeoutMs, java.util.function.BooleanSupplier condition) { throw new PlanError("no waits in this plan"); }
        public void parallel(List<Runnable> branches) { parallelBatches++; for (var b : branches) b.run(); }
    }

    private static Domain fullDomain() {
        // 7.0 on purpose: the key must join to 7 whatever numeric type the JSON round trip produced.
        return new Domain(rowsByEntity("{\"crm:Customer\":[{\"Name\":\"Acme\",\"Id\":7}],"
            + "\"erp:Customer\":[{\"Name\":\"Acme ERP\",\"CrmCustomerId\":7.0,\"ErpCustomerId\":\"C-1\"}],"
            + "\"erp:SalesOrder\":[{\"Status\":\"Open\",\"Total\":10,\"ErpCustomerId\":\"C-1\",\"ErpOrderId\":\"SO-1\"}],"
            + "\"erp:Shipment\":[{\"Status\":\"Sent\",\"Carrier\":\"X\",\"TrackingNumber\":\"T1\",\"ErpOrderId\":\"SO-1\"}],"
            + "\"erp:Invoice\":[{\"InvoiceNumber\":\"I-1\",\"Total\":10,\"Status\":\"Paid\",\"ErpOrderId\":\"SO-1\"}]}"), null);
    }

    private static Object input(int customerId) {
        return Json.parse("{\"tenantId\":\"t1\",\"correlationId\":\"corr-1\",\"customerId\":" + customerId + "}");
    }

    /** The handwritten workflow's loop, run in-process: sequential reads, same session, same row conversion. */
    private static Map<String, Object> reference(Domain d, int customerId) {
        var model = OrderToCashWorkflowModel.create();
        var session = new StitchSession(model, OrderToCashWorkflowModel.customerFulfilment(model, customerId));
        while (!session.isComplete()) {
            var wave = session.next();
            for (var read : wave) {
                var answer = asMap(asMap(d.executeActivity(new PlanRuntime.ActivityCall("foundgine.intent.read", read.taskQueue(),
                        Map.of("intent", read.toIntent()), 30000, null, false))).get("data"));
                var rows = new ArrayList<Map<String, Object>>();
                for (var r : (List<?>) answer.get("rows")) rows.add(asMap(r));
                session.accept(read, new DomainReadResponse(read.nodeId(), rows));
            }
        }
        var r = session.result();
        var out = new LinkedHashMap<String, Object>();
        out.put("rows", new ArrayList<Object>(r.rows()));
        out.put("truncated", new ArrayList<Object>(r.truncated()));
        return out;
    }

    @Test void stitches_the_customer_through_orders_to_shipments_and_invoices() throws Exception {
        var domain = fullDomain();
        var interp = new PlanInterpreter(plan(), domain, new StitchHooks());
        var result = asMap(interp.run(input(7)));

        var rows = (List<?>) result.get("rows");
        assertEquals(1, rows.size());
        var customer = asMap(rows.get(0));
        assertEquals("Acme", customer.get("Name"));
        var erpCustomer = asMap(((List<?>) customer.get("erpCustomer")).get(0));
        var order = asMap(((List<?>) erpCustomer.get("orders")).get(0));
        assertEquals(1, ((List<?>) order.get("shipments")).size());
        assertEquals(1, ((List<?>) order.get("invoices")).size());
        assertTrue(((List<?>) result.get("truncated")).isEmpty());
        assertEquals("Completed", interp.status());

        // customer, erpCustomer, orders, then shipments and invoices together
        assertEquals(5, domain.seen.size());
        assertEquals(List.of("crm", "erp", "erp", "erp", "erp"), domain.seen.stream().map(PlanRuntime.ActivityCall::taskQueue).toList());
        assertEquals(4, domain.parallelBatches); // one fan-out per wave: 1, 1, 1, then 2 reads in parallel
        assertEquals("t1", asMap(domain.seen.get(0).input()).get("tenantId"));
        assertEquals("corr-1", asMap(domain.seen.get(0).input()).get("correlationId"));
        assertTrue(domain.seen.stream().allMatch(c -> "foundgine.intent.read".equals(c.name()) && c.timeoutMs() == 30000
                && c.retry().maximumAttempts() == 3 && c.retry().doNotRetry().equals(List.of("IntentRejected", "Unauthorized"))));
    }

    @Test void gives_the_same_result_as_the_handwritten_loop() throws Exception {
        var planResult = new PlanInterpreter(plan(), fullDomain(), new StitchHooks()).run(input(7));
        assertEquals(Json.write(reference(fullDomain(), 7)), Json.write(planResult));
    }

    @Test void a_customer_with_no_erp_customer_reads_nothing_further() throws Exception {
        var domain = new Domain(rowsByEntity("{\"crm:Customer\":[{\"Name\":\"Acme\",\"Id\":7}]}"), null);
        var interp = new PlanInterpreter(plan(), domain, new StitchHooks());
        var result = asMap(interp.run(input(7)));

        assertEquals(1, ((List<?>) result.get("rows")).size());
        assertEquals(List.of(), asMap(((List<?>) result.get("rows")).get(0)).get("erpCustomer"));
        assertEquals(Json.write(reference(new Domain(rowsByEntity("{\"crm:Customer\":[{\"Name\":\"Acme\",\"Id\":7}]}"), null), 7)), Json.write(result));
    }

    @Test void a_denied_read_fails_the_workflow_and_is_not_retried_by_the_plan() throws Exception {
        var domain = new Domain(Map.of(), "Unauthorized");
        var e = assertThrows(PlanFailure.class, () -> new PlanInterpreter(plan(), domain, new StitchHooks()).run(input(7)));
        assertEquals("Unauthorized", e.type());
        assertEquals(1, domain.seen.size());
    }

    @Test void a_malformed_answer_ends_the_workflow_with_StitchRejected() throws Exception {
        var domain = new Domain(Map.of(), null);
        domain.omitRows = true; // a domain answering outside the contract: no rows list
        var interp = new PlanInterpreter(plan(), domain, new StitchHooks());
        var e = assertThrows(PlanApplicationFailure.class, () -> interp.run(input(7)));
        assertEquals("StitchRejected", e.type());
        assertTrue(e.getMessage().contains("without a rows list"));
        assertEquals(1, domain.seen.size());
        assertEquals("Failed", interp.status());
    }

    @Test void a_non_object_row_is_rejected_the_same_way() throws Exception {
        var domain = new Domain(rowsByEntity("{\"crm:Customer\":[7]}"), null);
        var e = assertThrows(PlanApplicationFailure.class, () -> new PlanInterpreter(plan(), domain, new StitchHooks()).run(input(7)));
        assertEquals("StitchRejected", e.type());
        assertTrue(e.getMessage().contains("not an object"));
    }

    @Test void a_hook_called_out_of_order_is_a_plan_error_not_a_workflow_failure() {
        var hooks = new StitchHooks();
        assertThrows(PlanError.class, () -> hooks.call("stitch.next", null));
        assertThrows(PlanError.class, () -> hooks.call("stitch.nope", null));
    }
}
