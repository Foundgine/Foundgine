package com.foundgine.runtime.controlplane;

import com.foundgine.runtime.controlplane.approvals.ApprovalRequest;
import com.foundgine.runtime.controlplane.policygateway.PolicyDecision;
import com.foundgine.runtime.routing.TaskContract;

/** <p>The result of governing a tool call: what happened, and — if permitted — how it should run. */
public record ToolCallGovernanceResult(
        PolicyDecision.PolicyOutcome outcome,
        String reason,
        TaskContract contract,
        ApprovalRequest pendingApproval) {}
