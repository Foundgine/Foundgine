package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgineMutations;
import com.foundgine.core.execution.ExecutionContext;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Holds a version mutation engine and its lifecycle admission until closed. */
public final class FoundgineVersionedMutationLease implements AutoCloseable {
    private final IFoundgineMutations engine;
    private final FoundgineVersionedRuntimeLease runtimeLease;
    private final String version;
    private final AtomicBoolean closed = new AtomicBoolean();
    FoundgineVersionedMutationLease(IFoundgineMutations engine, FoundgineVersionedRuntimeLease runtimeLease, String version) {
        this.engine = engine;
        this.runtimeLease = runtimeLease;
        this.version = version;
    }
    public IFoundgineMutations engine() { return engine; }

    /** Adds the version, fencing epoch, and opaque distributed lease ID to the execution context. */
    public ExecutionContext createExecutionContext(ExecutionContext context) {
        if (closed.get()) throw new IllegalStateException("Mutation lease is already closed.");
        if (runtimeLease.fencingEpoch() <= 0L)
            throw new IllegalStateException("A distributed lifecycle coordinator is required to issue a mutation fencing token.");
        if (!runtimeLease.renew()) throw new IllegalStateException("Version lifecycle lease was lost or fenced.");
        return (context == null ? ExecutionContext.EMPTY : context).withValues(Map.of(
                ExecutionContext.VERSION_FENCE_VERSION, version,
                ExecutionContext.VERSION_FENCE_EPOCH, runtimeLease.fencingEpoch(),
                ExecutionContext.VERSION_FENCE_LEASE_ID, runtimeLease.leaseId()));
    }
    @Override public void close() { if (closed.compareAndSet(false, true)) runtimeLease.close(); }
}
