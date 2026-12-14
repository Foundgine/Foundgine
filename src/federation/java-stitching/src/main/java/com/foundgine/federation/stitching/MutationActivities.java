package com.foundgine.federation.stitching;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;

/** The owner calls of a mutation. Both are idempotent for one (mutation, step), so Temporal may retry them. */
@ActivityInterface
public interface MutationActivities {
    @ActivityMethod(name = "ApplyMutationStep")
    String apply(String tenant, String mutationId, MutationWorkflow.StepInput step);

    @ActivityMethod(name = "CompensateMutationStep")
    boolean compensate(String tenant, String mutationId, MutationWorkflow.StepInput step);
}
