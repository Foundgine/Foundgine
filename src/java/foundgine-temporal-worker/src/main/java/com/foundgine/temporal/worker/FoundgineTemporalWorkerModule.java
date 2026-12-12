package com.foundgine.temporal.worker;

import io.temporal.worker.Worker;

/** Application-owned registration boundary for workflow implementations and activity implementations. */
public interface FoundgineTemporalWorkerModule {
    /** Register all workflow and activity implementations on the supplied worker. */
    void register(Worker worker);
}
