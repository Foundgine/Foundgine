package com.enterprise.orchestration;

import java.util.List;

/** MCP-to-Temporal contract. Tenant and initiator are supplied by the authenticated host, never by the model. */
public final class GroundedIntent {
    private GroundedIntent() {}

    public record Request(String text, String tenantId, String correlationId, String initiator) {}
    /** Kept at the original three-field shape so prior local-activity markers remain replay compatible. */
    public record GroundingRequest(String text, String tenantId, String correlationId) {}
    public record CustomerCandidateRequest(String tenantId, String customerName) {}
    public record CustomerCandidate(int customerId, String name, String email) {}
    public record Selection(String requestId, String workflowRef, String tenantId, String callerId, int customerId) {}
    public record Resolution(String requestId, int customerId, String status, String message) {}
    public record GroundingSnapshot(LexicalGrounder.Status status, String normalized, String concept,
                                    String customerName, List<LexicalGrounder.Candidate> candidates,
                                    List<LexicalGrounder.Trace> trace, OpenIntent.Plan plan, String message) {}
    public record StatusView(String status, String question, List<CustomerCandidate> candidates,
                             List<LexicalGrounder.Trace> trace, OpenIntent.Result data,
                             String workflowRef, String tenantId, String initiator,
                             Resolution lastResolution) {}
    public record Result(String status, String message, List<LexicalGrounder.Trace> trace,
                         OpenIntent.Result data, List<LexicalGrounder.Candidate> candidates) {}
}
