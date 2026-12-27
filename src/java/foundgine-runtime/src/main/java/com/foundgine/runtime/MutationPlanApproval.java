package com.foundgine.runtime;

import java.time.Instant;

/**
 * Java implementation corresponding to the {@code MutationPlanApproval} record declared alongside {@code IFoundgineMutations}.
 */
public record MutationPlanApproval(
        SemanticMutationRequest request,
        String approvalId,
        String planFingerprint,
        String approvedBy,
        Instant approvedAt,
        boolean selfApprovalAllowed) {

    public MutationPlanApproval(SemanticMutationRequest request, String approvalId, String planFingerprint,
            String approvedBy, Instant approvedAt) {
        this(request, approvalId, planFingerprint, approvedBy, approvedAt, false);
    }

    /**
     * A copy that states whether the approver may also execute. The engine refuses that by default. Allow it only
     * in host code where a human really confirmed their own change; never from model or request input.
     */
    public MutationPlanApproval withSelfApproval(boolean allowed) {
        return new MutationPlanApproval(request, approvalId, planFingerprint, approvedBy, approvedAt, allowed);
    }
}
