package com.enterprise.orchestration;

import static org.junit.jupiter.api.Assertions.*;

import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GroundedIntentWorkflowTest {
    private TestWorkflowEnvironment env;
    private Candidates candidateActivity;

    static final class Candidates implements CustomerResolutionActivities {
        List<GroundedIntent.CustomerCandidate> candidates;
        Candidates(List<GroundedIntent.CustomerCandidate> candidates) { this.candidates = candidates; }
        @Override public List<GroundedIntent.CustomerCandidate> search(GroundedIntent.CustomerCandidateRequest request) {
            assertEquals("tenant-a", request.tenantId());
            assertEquals("Acme", request.customerName());
            return candidates;
        }
    }

    static final class Domain implements OpenIntentActivities {
        @Override public OpenIntent.FragmentResult read(OpenIntent.FragmentRequest request) {
            var row = Map.ofEntries(
                    Map.entry("Id", 102), Map.entry("Name", "Acme Limited"), Map.entry("ErpCustomerId", "ERP-102"),
                    Map.entry("ErpOrderId", "SO-102"), Map.entry("Status", "Open"), Map.entry("Total", 100),
                    Map.entry("ErpShipmentId", "SHIP-102"), Map.entry("Carrier", "NZ Post"),
                    Map.entry("TrackingNumber", "TRACK-102"), Map.entry("ErpInvoiceId", "INV-102"),
                    Map.entry("InvoiceNumber", "INV-102"), Map.entry("DueAt", "2026-12-01"));
            return new OpenIntent.FragmentResult(Map.of("count", 1, "rows", List.of(row)));
        }
    }

    @BeforeEach void setUp() {
        env = TestWorkflowEnvironment.newInstance();
        var orchestration = env.newWorker(Contracts.ORCHESTRATION_QUEUE);
        orchestration.registerWorkflowImplementationTypes(GroundedIntentWorkflowImpl.class, OpenIntentStitchWorkflowImpl.class);
        orchestration.registerActivitiesImplementations(new GroundingActivitiesImpl(), new DomainRegistryActivitiesImpl());
        candidateActivity = new Candidates(List.of(
                new GroundedIntent.CustomerCandidate(102, "Acme Limited", "accounts@acme.co.nz"),
                new GroundedIntent.CustomerCandidate(205, "Acme Holdings", "finance@acme.co.nz")));
        env.newWorker(Contracts.CRM_QUEUE).registerActivitiesImplementations(candidateActivity, new Domain());
        env.newWorker(Contracts.ERP_QUEUE).registerActivitiesImplementations(new Domain());
        env.start();
    }

    @AfterEach void tearDown() { env.close(); }

    private GroundedIntentWorkflow workflow(String id) {
        return env.getWorkflowClient().newWorkflowStub(GroundedIntentWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(Contracts.ORCHESTRATION_QUEUE).setWorkflowId(id).build());
    }

    private static GroundedIntent.Request request() {
        return new GroundedIntent.Request(
                "Show me Acme's open orders, their shipment status and tracking numbers",
                "tenant-a", "corr-ambiguity", "user-1");
    }

    @Test void returnsActualCandidatesAndResumesTheSameWorkflowAfterAValidSignal() {
        var stub = workflow("GroundedIntent:tenant-a:ambiguity");
        WorkflowClient.start(stub::execute, request());

        var pending = awaitClarification(stub);
        assertEquals("NEEDS_CLARIFICATION", pending.status());
        assertEquals("Which Acme customer do you mean?", pending.question());
        assertEquals(List.of(102, 205), pending.candidates().stream().map(GroundedIntent.CustomerCandidate::customerId).toList());
        assertTrue(pending.trace().stream().anyMatch(t -> t.level().equals("L8")));

        stub.resolveBusinessIntent(new GroundedIntent.Selection(
                "selection-1", pending.workflowRef(), "tenant-a", "user-1", 205));

        var result = WorkflowStub.fromTyped(stub).getResult(GroundedIntent.Result.class);
        assertEquals("COMPLETED", result.status());
        assertTrue(result.trace().stream().anyMatch(t -> t.explanation().contains("Selected candidate")));
    }


    @Test void returnsNoMatchWhenTheTenantHasNoMatchingCustomer() {
        candidateActivity.candidates = List.of();
        var stub = workflow("GroundedIntent:tenant-a:no-match");
        WorkflowClient.start(stub::execute, request());
        var result = WorkflowStub.fromTyped(stub).getResult(GroundedIntent.Result.class);
        assertEquals("NO_MATCH", result.status());
        assertTrue(result.message().contains("No CRM customer matched"));
    }

    @Test void automaticallyGroundsAUniqueCustomer() {
        candidateActivity.candidates = List.of(
                new GroundedIntent.CustomerCandidate(102, "Acme Limited", "accounts@acme.co.nz"));
        var stub = workflow("GroundedIntent:tenant-a:single-match");
        WorkflowClient.start(stub::execute, request());
        var result = WorkflowStub.fromTyped(stub).getResult(GroundedIntent.Result.class);
        assertEquals("COMPLETED", result.status());
        assertNotNull(result.data());
    }

    @Test void rejectsAnInvalidCandidateWithoutLeavingTheClarificationState() {
        var stub = workflow("GroundedIntent:tenant-a:invalid");
        WorkflowClient.start(stub::execute, request());
        var pending = awaitClarification(stub);

        stub.resolveBusinessIntent(new GroundedIntent.Selection(
                "selection-invalid", pending.workflowRef(), "tenant-a", "user-1", 999));

        var status = stub.status();
        assertEquals("NEEDS_CLARIFICATION", status.status());
        assertEquals("REJECTED", status.lastResolution().status());
        assertTrue(status.lastResolution().message().contains("original candidate snapshot"));
    }

    @Test void rejectsForeignTenantAndForeignCallerSelections() {
        var stub = workflow("GroundedIntent:tenant-a:foreign");
        WorkflowClient.start(stub::execute, request());
        var pending = awaitClarification(stub);

        stub.resolveBusinessIntent(new GroundedIntent.Selection(
                "foreign-tenant", pending.workflowRef(), "tenant-b", "user-1", 102));
        assertEquals("REJECTED", stub.status().lastResolution().status());

        stub.resolveBusinessIntent(new GroundedIntent.Selection(
                "foreign-caller", pending.workflowRef(), "tenant-a", "user-2", 102));
        assertEquals("REJECTED", stub.status().lastResolution().status());
        assertEquals("NEEDS_CLARIFICATION", stub.status().status());
    }


    @Test void duplicateSelectionWithTheSameRequestIdIsIdempotent() {
        var stub = workflow("GroundedIntent:tenant-a:duplicate");
        WorkflowClient.start(stub::execute, request());
        var pending = awaitClarification(stub);
        var selection = new GroundedIntent.Selection(
                "selection-duplicate", pending.workflowRef(), "tenant-a", "user-1", 205);

        stub.resolveBusinessIntent(selection);
        stub.resolveBusinessIntent(selection);

        var result = WorkflowStub.fromTyped(stub).getResult(GroundedIntent.Result.class);
        assertEquals("COMPLETED", result.status());
        var finalStatus = stub.status();
        assertEquals("ACCEPTED", finalStatus.lastResolution().status());
        assertEquals("selection-duplicate", finalStatus.lastResolution().requestId());
    }

    @Test void clarificationExpiresAndCannotResume() {
        var stub = workflow("GroundedIntent:tenant-a:expired");
        WorkflowClient.start(stub::execute, request());
        awaitClarification(stub);

        env.sleep(java.time.Duration.ofHours(25));

        var result = WorkflowStub.fromTyped(stub).getResult(GroundedIntent.Result.class);
        assertEquals("EXPIRED", result.status());
    }

    private GroundedIntent.StatusView awaitClarification(GroundedIntentWorkflow stub) {
        for (int i = 0; i < 100; i++) {
            var status = stub.status();
            if ("NEEDS_CLARIFICATION".equals(status.status())) return status;
            env.sleep(java.time.Duration.ofMillis(20));
        }
        fail("Workflow did not reach clarification state.");
        return null;
    }
}
