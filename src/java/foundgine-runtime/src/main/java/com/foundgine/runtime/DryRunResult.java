package com.foundgine.runtime;

import com.foundgine.core.semantic.planning.PlanInspection;

/**
 * <p>Result of planning an intent without executing it. The returned fingerprint identifies the
 * exact authorized plan that was inspected.
 */
public record DryRunResult(PlanInspection inspection, boolean executionRequiredApproval) {

    public DryRunResult(PlanInspection inspection) {
        this(inspection, false);
    }
}
