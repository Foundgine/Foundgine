package com.enterprise.orchestration.plan.temporal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.enterprise.orchestration.CustomerToCashHooks;
import com.enterprise.orchestration.plan.Json;
import io.temporal.activity.Activity;
import io.temporal.activity.DynamicActivity;
import io.temporal.client.WorkflowOptions;
import io.temporal.common.converter.EncodedValues;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The CustomerToCash and QuoteToOrder plans hosted by {@link PlanWorkflow} on Temporal's time-skipping test server: the parent on
 * the CRM orchestration queue, the child on the Java orchestration queue, ERP and CRM activities as fakes. Mirrors
 * CustomerToCashE2ETest (simulator) and the C# CustomerToCashWorkflowTests, so the same journeys now run on the real engine
 * (retries, timers, child routing, signals, history).
 */
class CustomerToCashTemporalTest {
    private static final String QUOTE = "{\"schemaVersion\":1,\"tenantId\":\"acme\",\"quoteId\":7,\"opportunityId\":3,\"crmCustomerId\":42,"
            + "\"erpCustomerId\":\"ERP-9001\",\"correlationId\":\"corr-7\",\"total\":200.00,"
            + "\"lines\":[{\"sku\":\"SKU-1\",\"description\":\"Widget\",\"quantity\":2,\"unitPrice\":100.00}]}";

    private TestWorkflowEnvironment env;
    private final List<String> activities = Collections.synchronizedList(new ArrayList<>());
    private volatile String stockFailure;

    @BeforeEach
    void start() throws Exception {
        PlanRegistry.install(PlanRegistry.fromIr(Path.of("../../generated/workflow-ir.v1.json"), Map.<String, java.util.function.Supplier<com.enterprise.orchestration.plan.PlanHooks>>of(
                "CustomerToCashWorkflow", CustomerToCashHooks::new,
                "QuoteToOrderWorkflow", () -> com.enterprise.orchestration.plan.PlanHooks.NONE)));
        env = TestWorkflowEnvironment.newInstance();
        env.newWorker("crm-orchestration").registerWorkflowImplementationTypes(PlanWorkflow.class);
        env.newWorker("orchestration").registerWorkflowImplementationTypes(PlanWorkflow.class);
        DynamicActivity fake = (EncodedValues args) -> {
            var name = Activity.getExecutionContext().getInfo().getActivityType();
            activities.add(name);
            if (name.equals("erp.create-order-with-reservation")) {
                if (stockFailure != null) throw ApplicationFailure.newNonRetryableFailure(stockFailure, "InsufficientStock");
                return Map.of("erpOrderId", "SO-5001", "created", true);
            }
            return null;
        };
        env.newWorker("erp").registerActivitiesImplementations(fake);
        env.newWorker("crm").registerActivitiesImplementations(fake);
        env.start();
    }

    @AfterEach
    void stop() { env.close(); }

    private io.temporal.client.WorkflowStub begin(boolean approval) {
        var stub = env.getWorkflowClient().newUntypedWorkflowStub("CustomerToCashWorkflow",
                WorkflowOptions.newBuilder().setTaskQueue("crm-orchestration").setWorkflowId("CustomerToCash:acme:7").build());
        stub.start(Json.parse("{\"schemaVersion\":1,\"tenantId\":\"acme\",\"quoteId\":7,\"opportunityId\":3,\"crmCustomerId\":42,"
                + "\"correlationId\":\"corr-7\",\"approvalRequired\":" + approval + ",\"quote\":" + QUOTE + "}"));
        return stub;
    }

    private static Object shipment() { return Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpShipmentId\":\"SHP-1\",\"status\":\"Delivered\",\"carrier\":\"NZ Post\",\"trackingNumber\":\"T1\",\"version\":1}"); }
    private static Object invoice() { return Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpInvoiceId\":\"INV-1\",\"number\":\"2026-1\",\"total\":200.00,\"status\":\"Paid\",\"issuedAt\":\"2026-11-13T01:00:00Z\",\"dueAt\":null,\"version\":1}"); }
    private static Object payment() { return Json.parse("{\"tenantId\":\"acme\",\"erpOrderId\":\"SO-5001\",\"erpInvoiceId\":\"INV-1\",\"erpPaymentId\":\"PAY-1\",\"amount\":200.00,\"status\":\"Reconciled\",\"version\":1}"); }

    @SuppressWarnings("unchecked")
    @Test
    void the_whole_journey_completes_on_temporal() {
        var wf = begin(true);
        wf.signal("approval", Json.parse("{\"approved\":true,\"decidedBy\":\"boss\",\"reason\":\"\"}"));
        wf.signal("shipment", shipment());
        wf.signal("invoice", invoice());
        wf.signal("payment", payment());
        var r = wf.getResult(30, java.util.concurrent.TimeUnit.SECONDS, Map.class);
        assertEquals("Completed", r.get("status"));
        assertEquals("SO-5001", r.get("erpOrderId"));
        assertEquals("QuoteToOrder:acme:7", r.get("javaWorkflowId"));
        assertEquals(List.of("erp.create-order-with-reservation", "crm.record-erp-order"), List.copyOf(activities));
        assertEquals("Completed", wf.query("status", String.class));
    }

    @SuppressWarnings("unchecked")
    @Test
    void insufficient_stock_is_a_business_failure_not_a_failed_workflow() {
        stockFailure = "Insufficient stock for SKU-1.";
        var wf = begin(false);
        var r = wf.getResult(Map.class);
        assertEquals("Failed", r.get("status"));
        assertEquals("Insufficient stock for SKU-1.", r.get("reason"));
        assertTrue(activities.contains("crm.mark-order-failed"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void an_approval_that_never_arrives_expires_after_24_hours_of_skipped_time() {
        var r = begin(true).getResult(Map.class); // the time-skipping server fast-forwards the 24 h timer
        assertEquals("Expired", r.get("status"));
        assertEquals(List.of("crm.mark-order-failed"), List.copyOf(activities));
    }

    @Test
    void an_event_for_another_tenant_fails_the_workflow_with_InvalidFulfilmentEvent() {
        var wf = begin(false);
        wf.signal("shipment", Json.parse("{\"tenantId\":\"other\",\"erpOrderId\":\"SO-5001\",\"erpShipmentId\":\"SHP-1\",\"status\":\"Packed\",\"carrier\":null,\"trackingNumber\":null,\"version\":1}"));
        var e = org.junit.jupiter.api.Assertions.assertThrows(io.temporal.client.WorkflowFailedException.class, () -> wf.getResult(Map.class));
        assertEquals("InvalidFulfilmentEvent", ((ApplicationFailure) e.getCause()).getType());
    }
}
