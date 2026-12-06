package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgine;

/** Resolves isolated execution engines and controls model-release admission. */
public interface IFoundgineVersionedRuntimeCatalog {
    /** Resolves an active release. Retiring and retired releases fail closed. */
    IFoundgine get(String label);
    IFoundgine getDefault();

    /** Acquires an execution lease; close it when the request or mutation finishes. */
    FoundgineVersionedRuntimeLease acquire(String label);
    FoundgineVersionedRuntimeLease acquireDefault();
    int getInFlightCount(String label);

    /** Returns the lifecycle state of a registered release. */
    FoundgineModelLifecycleState getLifecycleState(String label);

    /** Stops admitting new resolutions while existing engine references may finish. */
    void beginRetirement(String label);

    /** Completes retirement only after all acquired executions have drained. */
    void completeRetirement(String label);

    /** Registers version-owned dependent-resource cleanup, invoked after local leases drain. */
    void registerRetirementCleanup(java.util.function.Consumer<String> cleanup);
}
