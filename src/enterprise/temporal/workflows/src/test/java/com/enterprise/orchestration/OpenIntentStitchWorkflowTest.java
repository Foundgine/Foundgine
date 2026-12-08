package com.enterprise.orchestration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OpenIntentStitchWorkflowTest {
    /** Stands in for a domain: records what it was asked and answers from a fixed table keyed by fragment id. */
    static class Domain implements OpenIntentActivities {
        final List<OpenIntent.FragmentRequest> seen = new ArrayList<>();
        final Map<String, Map<String, Object>> answers;
        final boolean deny;
        Domain(Map<String, Map<String, Object>> answers, boolean deny) { this.answers = answers; this.deny = deny; }
        public OpenIntent.FragmentResult read(OpenIntent.FragmentRequest request) {
            seen.add(request);
            if (deny) throw ApplicationFailure.newNonRetryableFailure("not allowed", "Unauthorized");
            return new OpenIntent.FragmentResult(answers.get(request.fragmentId()));
        }
    }

    TestWorkflowEnvironment env;

    @BeforeEach void setUp() { env = TestWorkflowEnvironment.newInstance(); }
    @AfterEach void tearDown() { env.close(); }

    private void start(Domain erp, Domain crm) {
        var orchestration = env.newWorker(Contracts.ORCHESTRATION_QUEUE);
        orchestration.registerWorkflowImplementationTypes(OpenIntentStitchWorkflowImpl.class);
        orchestration.registerActivitiesImplementations(new DomainRegistryActivitiesImpl());
        env.newWorker(Contracts.ERP_QUEUE).registerActivitiesImplementations(erp);
        env.newWorker(Contracts.CRM_QUEUE).registerActivitiesImplementations(crm);
        env.start();
    }

    private OpenIntentStitchWorkflow workflow(String id) {
        return env.getWorkflowClient().newWorkflowStub(OpenIntentStitchWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(Contracts.ORCHESTRATION_QUEUE).setWorkflowId(id).build());
    }

    private static OpenIntent.Plan orderThenQuotePlan() {
        return new OpenIntent.Plan(1, "t1", "corr-1", Map.of("quoteId", 7), List.of(
                new OpenIntent.Fragment("erp-order", "erp", List.of(),
                        Map.of("read", "SalesOrder", "where", Map.of("QuoteId", "$in.quoteId"))),
                new OpenIntent.Fragment("crm-quote", "crm", List.of("erp-order"),
                        Map.of("read", "Quote", "where", Map.of("Id", "$in.quoteId", "ErpOrderId", "$erp-order.id")))));
    }

    @Test void stitchesTwoDomainsAndFeedsTheFirstResultIntoTheSecondIntent() {
        var erp = new Domain(Map.of("erp-order", Map.of("id", "SO-1", "status", "Open")), false);
        var crm = new Domain(Map.of("crm-quote", Map.of("id", 7, "status", "Ordered")), false);
        start(erp, crm);

        var result = workflow("stitch-ok").stitch(orderThenQuotePlan());

        assertEquals("Completed", result.status());
        assertEquals(List.of("erp-order", "crm-quote"), result.order());
        assertEquals("SO-1", ((Map<?, ?>) result.results().get("erp-order")).get("id"));
        // The CRM saw the ERP order id inside its own intent, bound by the workflow, and the original input.
        var crmIntent = crm.seen.get(0).intent();
        var where = (Map<?, ?>) crmIntent.get("where");
        assertEquals("SO-1", where.get("ErpOrderId"));
        assertEquals(7, where.get("Id"));
        assertEquals("t1", crm.seen.get(0).tenantId());
    }

    @Test void aDeniedFragmentFailsThePlanAndLaterFragmentsNeverRun() {
        var erp = new Domain(Map.of(), true);
        var crm = new Domain(Map.of("crm-quote", Map.of("id", 7)), false);
        start(erp, crm);

        var ex = assertThrows(WorkflowFailedException.class, () -> workflow("stitch-denied").stitch(orderThenQuotePlan()));
        assertTrue(ex.getCause() instanceof ApplicationFailure);
        assertEquals("IntentFragmentFailed", ((ApplicationFailure) ex.getCause()).getType());
        assertEquals(1, erp.seen.size()); // Unauthorized is not retried
        assertEquals(0, crm.seen.size());
    }

    @Test void anInvalidPlanIsRejectedBeforeAnyDomainIsCalled() {
        var erp = new Domain(Map.of(), false);
        var crm = new Domain(Map.of(), false);
        start(erp, crm);
        var bad = new OpenIntent.Plan(1, "t1", "c", Map.of(), List.of(
                new OpenIntent.Fragment("x", "warehouse", List.of(), Map.of("read", "Thing"))));

        var ex = assertThrows(WorkflowFailedException.class, () -> workflow("stitch-invalid").stitch(bad));
        assertEquals("InvalidIntentPlan", ((ApplicationFailure) ex.getCause()).getType());
        assertEquals(0, erp.seen.size() + crm.seen.size());
    }
}
