package com.foundgine.extensions.temporal.hosting;

import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;
import com.foundgine.workflow.IntentComposition;
import java.util.Optional;

/**
 * Application-owned: grounds an open intent into a plan for a registered federated workflow. A plan never carries
 * operation names, so a caller can only reach operations the host has bound.
 */
@FunctionalInterface
public interface IFoundgineWorkflowIntentPlanner {
    /** @return empty when the intent is refused or cannot be grounded */
    Optional<Planned> plan(String intent, SecurityExecutionContext caller);

    record Planned(String process, IntentComposition.Plan plan) {}
}
