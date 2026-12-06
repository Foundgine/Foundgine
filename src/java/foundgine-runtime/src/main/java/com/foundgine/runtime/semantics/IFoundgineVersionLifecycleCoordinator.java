package com.foundgine.runtime.semantics;

import java.time.Duration;

/** Coordinates version admission and execution leases across runtime instances. Implementations must be atomic and fail closed. */
public interface IFoundgineVersionLifecycleCoordinator {
    FoundgineVersionLifecycleSnapshot getSnapshot(String version);
    long acquireLease(String version, String leaseId, Duration leaseDuration);
    boolean renewLease(String version, String leaseId, long fencingEpoch, Duration leaseDuration);
    void releaseLease(String version, String leaseId, long fencingEpoch);
    long beginRetirement(String version);
    void completeRetirement(String version, long fencingEpoch);
}
