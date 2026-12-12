package com.foundgine.extensions.temporal;

import com.foundgine.extensions.temporal.configuration.FoundgineTemporalOptions;
import com.foundgine.extensions.temporal.hosting.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FoundgineWorkflowStarterIdentityTest {
    @Test
    void usesTheSameDeterministicTenantProcessBusinessKeyIdentityAsTheCSharpHost() {
        var options = new FoundgineTemporalOptions();
        var starter = new FoundgineWorkflowStarter(new NoopClient(), new FoundgineProcessCatalog(), options);
        assertEquals("foundgine/acme/customer-health/CUST-1001",
                starter.workflowId("acme", "customer-health", "CUST-1001"));
    }

    @Test
    void rejectsUnsafeIdentitySegmentsBeforeStartingAWorkflow() {
        var starter = new FoundgineWorkflowStarter(new NoopClient(), new FoundgineProcessCatalog(),
                new FoundgineTemporalOptions());
        assertThrows(IllegalArgumentException.class, () -> starter.workflowId("tenant/other", "orders", "42"));
    }

    private static final class NoopClient implements IFoundgineWorkflowClient {
        @Override public boolean start(String id, com.foundgine.extensions.temporal.contracts.FoundgineProcessInput input) { return true; }
        @Override public FoundgineWorkflowDescription describe(String id) { return null; }
        @Override public boolean signalDecision(String id, com.foundgine.extensions.temporal.contracts.FoundgineApprovalDecision decision) { return false; }
        @Override public boolean cancel(String id) { return false; }
    }
}
