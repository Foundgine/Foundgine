package com.foundgine.runtime.controlplane.approvals;

import java.util.Optional;

public interface IApprovalStore {
    ApprovalRequest create(String requestFingerprint, int requiredApprovals);

    default ApprovalRequest create(String requestFingerprint) {
        return create(requestFingerprint, 1);
    }

    Optional<ApprovalRequest> tryGet(String approvalId);

    ApprovalRequest recordDecision(String approvalId, ApprovalRequest.ApprovalGrant grant);
}
