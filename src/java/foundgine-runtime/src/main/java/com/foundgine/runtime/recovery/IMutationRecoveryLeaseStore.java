package com.foundgine.runtime.recovery;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/** Optional distributed capability for exclusive, monotonically fenced mutation recovery ownership. */
public interface IMutationRecoveryLeaseStore {
    record RecoveryLease(String requestId, String ownerId, long epoch, Instant expiresAt) {}
    Optional<RecoveryLease> tryAcquireRecoveryLease(String requestId, String ownerId, Duration duration);
    Optional<RecoveryLease> tryRenewRecoveryLease(RecoveryLease lease, Duration duration);
    void releaseRecoveryLease(RecoveryLease lease);
    Optional<MutationExecutionRecord> tryUpdateWithRecoveryLease(long expectedVersion,
            MutationExecutionRecord updated, RecoveryLease lease);
}
