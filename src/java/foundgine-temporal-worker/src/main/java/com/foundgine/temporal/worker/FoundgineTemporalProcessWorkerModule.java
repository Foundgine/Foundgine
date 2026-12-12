package com.foundgine.temporal.worker;

import io.temporal.worker.Worker;
import java.util.Objects;

/** Ready-made registration module for the Foundgine process workflow and its host-configured activities. */
public final class FoundgineTemporalProcessWorkerModule implements FoundgineTemporalWorkerModule {
    private final TemporalFoundgineActivities activities;

    public FoundgineTemporalProcessWorkerModule(TemporalFoundgineActivities activities) {
        this.activities = Objects.requireNonNull(activities, "activities");
    }

    @Override public void register(Worker worker) {
        worker.registerWorkflowImplementationTypes(TemporalFoundgineProcessWorkflow.class);
        worker.registerActivitiesImplementations(activities);
    }
}
