package com.enterprise.orchestration;

import static org.junit.jupiter.api.Assertions.*;

import io.temporal.client.WorkflowOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ComposedIntentWorkflowTest {
    static class Domain implements OpenIntentActivities {
        final List<String> seen = new ArrayList<>();
        final List<Map<String, Object>> rows;
        Domain(List<Map<String, Object>> rows) { this.rows = rows; }
        public OpenIntent.FragmentResult read(OpenIntent.FragmentRequest request) {
            seen.add(request.fragmentId());
            return new OpenIntent.FragmentResult(Map.of("count", rows.size(), "rows", rows));
        }
    }

    @Test void anEmptyParentSkipsTheChildDomainCall() {
        try (var env = TestWorkflowEnvironment.newInstance()) {
            var crm = new Domain(List.of());
            var erp = new Domain(List.of());
            var orchestration = env.newWorker(Contracts.ORCHESTRATION_QUEUE);
            orchestration.registerWorkflowImplementationTypes(ComposedIntentWorkflowImpl.class, OpenIntentStitchWorkflowImpl.class);
            orchestration.registerActivitiesImplementations(new ComposeActivitiesImpl(), new DomainRegistryActivitiesImpl());
            env.newWorker(Contracts.CRM_QUEUE).registerActivitiesImplementations(crm);
            env.newWorker(Contracts.ERP_QUEUE).registerActivitiesImplementations(erp);
            env.start();
            var workflow = env.getWorkflowClient().newWorkflowStub(ComposedIntentWorkflow.class,
                    WorkflowOptions.newBuilder().setTaskQueue(Contracts.ORCHESTRATION_QUEUE).setWorkflowId("composed-1").build());

            var result = workflow.run(new InboundIntent.Request(1, "t1", "c1", List.of(
                    new InboundIntent.Item("customer", "crm", "Customer", List.of("Name"), Map.of("Id", 1), null),
                    new InboundIntent.Item("account", "erp", "Customer", List.of("Name"), null, null))));

            assertEquals("Completed", result.status());
            assertEquals(List.of("customer"), crm.seen);
            assertTrue(erp.seen.isEmpty());
        }
    }
}
