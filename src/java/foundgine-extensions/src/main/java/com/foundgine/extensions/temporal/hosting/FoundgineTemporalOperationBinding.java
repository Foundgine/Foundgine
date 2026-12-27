package com.foundgine.extensions.temporal.hosting;

import java.time.Duration;

/** Explicit execution binding. Operation names are never inferred from semantic metadata. */
public record FoundgineTemporalOperationBinding(String operation, String compensationOperation,
        boolean requiresApproval, Duration approvalTimeout, String integration,
        boolean allowInitiatorApproval) {
    public FoundgineTemporalOperationBinding {
        if (operation == null || operation.isBlank()) throw new IllegalArgumentException("Operation name is required.");
        if (requiresApproval && approvalTimeout != null && (approvalTimeout.isZero() || approvalTimeout.isNegative()))
            throw new IllegalArgumentException("Approval timeout must be positive.");
    }
    public FoundgineTemporalOperationBinding(String operation, String compensationOperation,
            boolean requiresApproval, Duration approvalTimeout, String integration) {
        this(operation, compensationOperation, requiresApproval, approvalTimeout, integration, false);
    }
    public FoundgineTemporalOperationBinding(String operation) { this(operation, null, false, null, null); }
}
