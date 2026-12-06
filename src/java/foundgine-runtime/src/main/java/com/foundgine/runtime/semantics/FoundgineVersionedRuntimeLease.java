package com.foundgine.runtime.semantics;

import com.foundgine.runtime.IFoundgine;
import java.util.concurrent.atomic.AtomicBoolean;

/** Holds an admitted version execution until closed. */
public final class FoundgineVersionedRuntimeLease implements AutoCloseable {
    private final IFoundgine engine;
    private final Runnable release;
    private final java.util.function.BooleanSupplier renew;
    private final long fencingEpoch;
    private final String leaseId;
    private final AtomicBoolean closed = new AtomicBoolean();
    FoundgineVersionedRuntimeLease(IFoundgine engine, Runnable release) { this(engine, "", release, 0L, () -> true); }
    FoundgineVersionedRuntimeLease(IFoundgine engine, String leaseId, Runnable release, long fencingEpoch, java.util.function.BooleanSupplier renew) {
        this.engine = engine; this.leaseId = leaseId; this.release = release; this.fencingEpoch = fencingEpoch; this.renew = renew;
    }
    public IFoundgine engine() { return engine; }
    public long fencingEpoch() { return fencingEpoch; }
    public String leaseId() { return leaseId; }
    /** Renews the distributed lease; false means it was lost or fenced. */
    public boolean renew() { return renew.getAsBoolean(); }
    @Override public void close() { if (closed.compareAndSet(false, true)) release.run(); }
}
