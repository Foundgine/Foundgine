package com.foundgine.runtime;

import com.foundgine.core.semantic.SemanticRequest;

import java.time.Instant;

/**
 * <p>Approval bound to the exact authorized semantic plan represented by the fingerprint. It is not
 * an authorization grant and cannot be reused for a different plan.
 */
public record PlanApproval(
        SemanticRequest request,
        String approvalId,
        String planFingerprint,
        String semanticModelVersion,
        int capabilityContractVersion,
        int capabilityVersion,
        int intentVersion,
        int planVersion,
        String approvedBy,
        Instant approvedAt) {}
