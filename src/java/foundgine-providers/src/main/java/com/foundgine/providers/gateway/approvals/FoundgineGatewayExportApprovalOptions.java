package com.foundgine.providers.gateway.approvals;

import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import java.time.Duration;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Host settings for export approval. There is deliberately no self-approval mode.
 *
 * @param isApprover whether a caller may approve exports; evaluate trusted claims or warrant data only
 * @param isApproverStillEligible optional; checked at execution with the recorded approver subject and tenant.
 *     Without it, an approver who loses the role after approving must be handled by revoking the approval.
 * @param lifetime time from request to last possible execution; null means ten minutes, at most 24 hours
 */
public record FoundgineGatewayExportApprovalOptions(Predicate<SecurityExecutionContext> isApprover,
        BiPredicate<String, String> isApproverStillEligible, Duration lifetime) {
    public FoundgineGatewayExportApprovalOptions {
        Objects.requireNonNull(isApprover, "isApprover");
        if (lifetime == null) lifetime = Duration.ofMinutes(10);
        if (lifetime.isZero() || lifetime.isNegative() || lifetime.compareTo(Duration.ofHours(24)) > 0)
            throw new IllegalArgumentException("Approval lifetime must be greater than zero and no more than 24 hours.");
    }
}
