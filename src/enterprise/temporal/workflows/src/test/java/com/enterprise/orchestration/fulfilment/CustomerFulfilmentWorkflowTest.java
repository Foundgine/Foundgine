package com.enterprise.orchestration.fulfilment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.enterprise.orchestration.Contracts;
import com.enterprise.orchestration.OpenIntent;
import com.enterprise.orchestration.OpenIntentActivities;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CustomerFulfilmentWorkflowTest {
    private static Map<String, Object> row(Object... kv) {
        var m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Answers by the entity named in the intent, whichever fragment id the session gave it. */
    static class Domain implements OpenIntentActivities {
        final List<OpenIntent.FragmentRequest> seen = Collections.synchronizedList(new ArrayList<>());
        final Map<String, List<Map<String, Object>>> byEntity;
        final String failWith;
        boolean omitRows;
        Domain(Map<String, List<Map<String, Object>>> byEntity, String failWith) { this.byEntity = byEntity; this.failWith = failWith; }
        public OpenIntent.FragmentResult read(OpenIntent.FragmentRequest request) {
            seen.add(request);
            if (failWith != null) throw ApplicationFailure.newNonRetryableFailure("not allowed", failWith);
            if (omitRows) return new OpenIntent.FragmentResult(Map.of("count", 0));
            var rows = byEntity.getOrDefault((String) request.intent().get("read"), List.of());
            return new OpenIntent.FragmentResult(Map.of("count", rows.size(), "rows", rows));
        }
    }

    TestWorkflowEnvironment env;

    @BeforeEach void setUp() { env = TestWorkflowEnvironment.newInstance(); }
    @AfterEach void tearDown() { env.close(); }

    private void start(Domain erp, Domain crm) {
        env.newWorker(Contracts.ORCHESTRATION_QUEUE).registerWorkflowImplementationTypes(CustomerFulfilmentWorkflowImpl.class);
        env.newWorker(Contracts.ERP_QUEUE).registerActivitiesImplementations(erp);
        env.newWorker(Contracts.CRM_QUEUE).registerActivitiesImplementations(crm);
        env.start();
    }

    private CustomerFulfilmentWorkflow workflow(String id) {
        return env.getWorkflowClient().newWorkflowStub(CustomerFulfilmentWorkflow.class,
            WorkflowOptions.newBuilder().setTaskQueue(Contracts.ORCHESTRATION_QUEUE).setWorkflowId(id).build());
    }

    @Test void stitchesCustomerThroughOrdersToShipmentsAndInvoices() {
        var crm = new Domain(Map.of("Customer", List.of(row("Name", "Acme", "Id", 7))), null);
        var erp = new Domain(Map.of(
            // 7.0 on purpose: the key must join to 7 whatever numeric type the JSON round trip produced.
            "Customer", List.of(row("Name", "Acme ERP", "CrmCustomerId", 7.0, "ErpCustomerId", "C-1")),
            "SalesOrder", List.of(row("Status", "Open", "Total", 10, "ErpCustomerId", "C-1", "ErpOrderId", "SO-1")),
            "Shipment", List.of(row("Status", "Sent", "Carrier", "X", "TrackingNumber", "T1", "ErpOrderId", "SO-1")),
            "Invoice", List.of(row("InvoiceNumber", "I-1", "Total", 10, "Status", "Paid", "ErpOrderId", "SO-1"))), null);
        start(erp, crm);

        var result = workflow("fulfil-ok").run(new CustomerFulfilmentWorkflow.Input("t1", "corr-1", 7));

        assertEquals(1, result.rows().size());
        var customer = result.rows().get(0);
        assertEquals("Acme", customer.get("Name"));
        var erpCustomer = (Map<?, ?>) ((List<?>) customer.get("erpCustomer")).get(0);
        var order = (Map<?, ?>) ((List<?>) erpCustomer.get("orders")).get(0);
        assertEquals(1, ((List<?>) order.get("shipments")).size());
        assertEquals(1, ((List<?>) order.get("invoices")).size());
        assertTrue(result.truncated().isEmpty());
        assertEquals("t1", crm.seen.get(0).tenantId());
        assertEquals(1, crm.seen.size());
        assertEquals(4, erp.seen.size()); // customer, orders, shipments, invoices
    }

    @Test void aCustomerWithNoErpCustomerReadsNothingFurther() {
        var crm = new Domain(Map.of("Customer", List.of(row("Name", "Acme", "Id", 7))), null);
        var erp = new Domain(Map.of(), null);
        start(erp, crm);

        var result = workflow("fulfil-empty").run(new CustomerFulfilmentWorkflow.Input("t1", "corr-2", 7));

        assertEquals(1, result.rows().size());
        assertEquals(List.of(), result.rows().get(0).get("erpCustomer"));
        assertEquals(1, erp.seen.size()); // only the ERP customer read; nothing to join, so no order/shipment/invoice reads
    }

    @Test void aDeniedReadFailsTheWorkflow() {
        var crm = new Domain(Map.of(), "Unauthorized");
        start(new Domain(Map.of(), null), crm);

        assertThrows(WorkflowFailedException.class, () -> workflow("fulfil-denied").run(new CustomerFulfilmentWorkflow.Input("t1", "corr-3", 7)));
        assertEquals(1, crm.seen.size()); // Unauthorized is not retried
    }

    @Test void aMalformedAnswerEndsTheWorkflowWithStitchRejectedAndIsNotRetried() {
        var crm = new Domain(Map.of(), null);
        crm.omitRows = true; // a domain answering outside the contract: no rows list
        start(new Domain(Map.of(), null), crm);

        var e = assertThrows(WorkflowFailedException.class,
            () -> workflow("fulfil-malformed").run(new CustomerFulfilmentWorkflow.Input("t1", "corr-4", 7)));
        assertEquals("StitchRejected", ((ApplicationFailure) e.getCause()).getType());
        assertEquals(1, crm.seen.size()); // ending the workflow, not failing the workflow task, so no replay storm
    }
}
