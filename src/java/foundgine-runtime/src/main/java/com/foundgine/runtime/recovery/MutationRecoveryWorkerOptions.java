package com.foundgine.runtime.recovery;

import java.time.Duration;
import java.util.Objects;

/**
 * Scheduling of the background recovery worker. Independent of any ledger or provider technology.
 *
 * @param enabled           when false the worker does nothing (default true)
 * @param pollInterval      wait between passes when the last pass found nothing more to do (default 30 s)
 * @param batchSize         executions reconciled per pass (default 50)
 * @param maxConcurrency    executions reconciled in parallel within a pass; each takes its own distributed lease (default 4)
 * @param maxScan           most unresolved records read per pass while looking for eligible work; deferred records
 *                          cannot starve newer ones (default 1000)
 * @param maxFailureBackoff longest wait after consecutive failed passes (default 5 min)
 * @param maxRecordBackoff  longest deferral of one record the provider keeps answering "unknown" for (default 15 min)
 * @param jitterFraction    random spread (0..1) applied to waits so replicas do not poll in lockstep (default 0.2)
 */
public record MutationRecoveryWorkerOptions(boolean enabled, Duration pollInterval, int batchSize, int maxConcurrency,
        int maxScan, Duration maxFailureBackoff, Duration maxRecordBackoff, double jitterFraction) {

    public MutationRecoveryWorkerOptions {
        Objects.requireNonNull(pollInterval, "pollInterval");
        Objects.requireNonNull(maxFailureBackoff, "maxFailureBackoff");
        Objects.requireNonNull(maxRecordBackoff, "maxRecordBackoff");
        if (pollInterval.isZero() || pollInterval.isNegative()) throw new IllegalArgumentException("pollInterval must be positive");
        if (batchSize < 1 || batchSize > 1_000) throw new IllegalArgumentException("batchSize must be 1..1000");
        if (maxConcurrency < 1 || maxConcurrency > 64) throw new IllegalArgumentException("maxConcurrency must be 1..64");
        if (maxScan < batchSize || maxScan > 100_000) throw new IllegalArgumentException("maxScan must be batchSize..100000");
        if (maxFailureBackoff.compareTo(pollInterval) < 0) throw new IllegalArgumentException("maxFailureBackoff must be >= pollInterval");
        if (maxRecordBackoff.compareTo(pollInterval) < 0) throw new IllegalArgumentException("maxRecordBackoff must be >= pollInterval");
        if (jitterFraction < 0 || jitterFraction > 1) throw new IllegalArgumentException("jitterFraction must be 0..1");
    }

    public static MutationRecoveryWorkerOptions defaults() {
        return new MutationRecoveryWorkerOptions(true, Duration.ofSeconds(30), 50, 4, 1_000,
                Duration.ofMinutes(5), Duration.ofMinutes(15), 0.2);
    }

    public MutationRecoveryWorkerOptions withEnabled(boolean v) {
        return new MutationRecoveryWorkerOptions(v, pollInterval, batchSize, maxConcurrency, maxScan, maxFailureBackoff, maxRecordBackoff, jitterFraction);
    }

    public MutationRecoveryWorkerOptions withPollInterval(Duration v) {
        return new MutationRecoveryWorkerOptions(enabled, v, batchSize, maxConcurrency, maxScan, maxFailureBackoff, maxRecordBackoff, jitterFraction);
    }

    public MutationRecoveryWorkerOptions withBatchSize(int v) {
        return new MutationRecoveryWorkerOptions(enabled, pollInterval, v, maxConcurrency, maxScan, maxFailureBackoff, maxRecordBackoff, jitterFraction);
    }

    public MutationRecoveryWorkerOptions withMaxConcurrency(int v) {
        return new MutationRecoveryWorkerOptions(enabled, pollInterval, batchSize, v, maxScan, maxFailureBackoff, maxRecordBackoff, jitterFraction);
    }

    public MutationRecoveryWorkerOptions withMaxRecordBackoff(Duration v) {
        return new MutationRecoveryWorkerOptions(enabled, pollInterval, batchSize, maxConcurrency, maxScan, maxFailureBackoff, v, jitterFraction);
    }

    public MutationRecoveryWorkerOptions withJitterFraction(double v) {
        return new MutationRecoveryWorkerOptions(enabled, pollInterval, batchSize, maxConcurrency, maxScan, maxFailureBackoff, maxRecordBackoff, v);
    }
}
