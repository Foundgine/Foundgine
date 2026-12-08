package com.enterprise.orchestration;

import java.util.List;

/**
 * The single definition of how a clarification selection is judged, and of the states a grounded-intent workflow reports.
 * Pure and deterministic (no Temporal, no clock), so the workflow runs it inside its signal handler and the CRM MCP tool
 * runs the identical C# port ({@code Crm.Api.Integration.ClarificationRules}) before it signals. Both are driven by
 * contracts/conformance/clarification-rules.v1.json.
 *
 * <p>Order of checks (authorization first, so a foreign caller can neither probe nor burn a requestId):
 * requestId, workflowRef, tenant, caller, then idempotency, then state, then candidate membership.
 */
public final class ClarificationRules {
    private ClarificationRules() {}

    public static final String AWAITING = "NEEDS_CLARIFICATION";
    /** States in which the workflow is still progressing by itself; clients poll through these. */
    public static final List<String> IN_PROGRESS = List.of("STARTED", "GROUNDING", "RESOLVING", "RUNNING");
    /** States that never change again. */
    public static final List<String> TERMINAL = List.of("COMPLETED", "NO_MATCH", "EXPIRED", "UNSUPPORTED", "FAILED");

    public enum Outcome { ACCEPT, REPLAY, REJECT }
    public enum Code {
        NONE, REQUEST_ID_REQUIRED, WORKFLOW_MISMATCH, TENANT_MISMATCH, CALLER_MISMATCH,
        REQUEST_ID_REUSED, NOT_AWAITING, CANDIDATE_NOT_FOUND
    }

    /** A previous resolution recorded under the same requestId. */
    public record Prior(int customerId, String status) {}
    /** What the workflow knows: its own identity, owner, state and the recorded candidate snapshot. */
    public record Context(String workflowRef, String tenantId, String initiator, String state,
                          List<Integer> candidateIds, Prior prior) {}
    public record Selection(String requestId, String workflowRef, String tenantId, String callerId, int customerId) {}
    public record Decision(Outcome outcome, Code code, String message) {
        /** Authorization rejections are never recorded against the requestId. */
        public boolean authorizationFailure() {
            return code == Code.WORKFLOW_MISMATCH || code == Code.TENANT_MISMATCH || code == Code.CALLER_MISMATCH
                    || code == Code.REQUEST_ID_REQUIRED;
        }
    }

    public static Decision decide(Context ctx, Selection s) {
        if (s == null || s.requestId() == null || s.requestId().isBlank())
            return reject(Code.REQUEST_ID_REQUIRED, "A non-empty requestId is required.");
        if (ctx.workflowRef() == null || !ctx.workflowRef().equals(s.workflowRef()))
            return reject(Code.WORKFLOW_MISMATCH, "The workflow reference does not match the original workflow.");
        if (ctx.tenantId() == null || !ctx.tenantId().equals(s.tenantId()))
            return reject(Code.TENANT_MISMATCH, "The authenticated tenant does not own this workflow.");
        if (ctx.initiator() == null || !ctx.initiator().equals(s.callerId()))
            return reject(Code.CALLER_MISMATCH, "The caller is not authorized to resolve this workflow.");
        if (ctx.prior() != null) {
            if (ctx.prior().customerId() == s.customerId()) return new Decision(Outcome.REPLAY, Code.NONE, "Idempotent replay.");
            return reject(Code.REQUEST_ID_REUSED, "The requestId was already used for a different candidate.");
        }
        if (!AWAITING.equals(ctx.state()))
            return reject(Code.NOT_AWAITING, "The workflow is no longer awaiting clarification.");
        if (!ctx.candidateIds().contains(s.customerId()))
            return reject(Code.CANDIDATE_NOT_FOUND, "The selected customer is not in the original candidate snapshot.");
        return new Decision(Outcome.ACCEPT, Code.NONE, "The original workflow will resume with the selected CRM customer.");
    }

    private static Decision reject(Code code, String message) { return new Decision(Outcome.REJECT, code, message); }
}
