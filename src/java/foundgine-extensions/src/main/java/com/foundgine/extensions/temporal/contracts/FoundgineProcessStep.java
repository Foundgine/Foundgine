package com.foundgine.extensions.temporal.contracts;

import java.time.Duration;
import java.util.List;

/** One ordered, grounded operation in a server-owned process definition. */
public record FoundgineProcessStep(String name, String operation, String compensationOperation,
        boolean requiresApproval, Duration approvalTimeout, String integration,
        FoundgineGroundedStepContext grounding, boolean allowInitiatorApproval) {
    public FoundgineProcessStep {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("Step name is required.");
        if (operation == null || operation.isBlank()) throw new IllegalArgumentException("Step operation is required.");
        if (requiresApproval && approvalTimeout != null && (approvalTimeout.isZero() || approvalTimeout.isNegative()))
            throw new IllegalArgumentException("Approval timeout must be positive.");
    }
    public FoundgineProcessStep(String name, String operation, String compensationOperation,
            boolean requiresApproval, Duration approvalTimeout, String integration,
            FoundgineGroundedStepContext grounding) {
        this(name, operation, compensationOperation, requiresApproval, approvalTimeout, integration, grounding, false);
    }
    public FoundgineProcessStep(String name, String operation) { this(name, operation, null, false, null, null, null); }
    public FoundgineProcessStep(String name, String operation, String compensationOperation,
            boolean requiresApproval, Duration approvalTimeout) {
        this(name, operation, compensationOperation, requiresApproval, approvalTimeout, null, null);
    }
    public FoundgineProcessStep(String name, String operation, String compensationOperation) {
        this(name, operation, compensationOperation, false, null, null, null);
    }
    public FoundgineProcessStep(String name, String operation, String compensationOperation,
            boolean requiresApproval, Duration approvalTimeout, String integration) {
        this(name, operation, compensationOperation, requiresApproval, approvalTimeout, integration, null);
    }
}
