package com.foundgine.federation.stitching;

import com.foundgine.federation.mutation.Step;
import com.foundgine.federation.mutation.StepPort;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.workflow.Json;

/** Forwards the activities to the owner write APIs. */
public final class MutationActivitiesImpl implements MutationActivities {
    private final StepPort port;

    public MutationActivitiesImpl(StepPort port) { this.port = port; }

    @Override
    public String apply(String tenant, String mutationId, MutationWorkflow.StepInput step) {
        return port.apply(tenant, mutationId, step(step));
    }

    @Override
    public boolean compensate(String tenant, String mutationId, MutationWorkflow.StepInput step) {
        return port.compensate(tenant, mutationId, step(step));
    }

    private static Step step(MutationWorkflow.StepInput input) {
        return new Step(input.id(), input.service(), input.model(), SyncPlan.map(Json.parse(input.data())));
    }
}
