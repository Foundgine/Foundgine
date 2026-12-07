package com.foundgine.runtime;

import java.time.Instant;

public record MutationPlanApproval(
        SemanticMutationRequest request,
        String approvalId,
        String planFingerprint,
        String approvedBy,
        Instant approvedAt) {}
