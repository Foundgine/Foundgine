package com.foundgine.extensions.temporal.contracts;

import java.time.Duration;

/** Activity retry/timeout policy captured at start so workflow code stays deterministic across deploys. */
public record FoundgineActivityPolicy(Duration startToCloseTimeout, int maximumAttempts, Duration initialInterval,
        Duration maximumInterval) {
    public FoundgineActivityPolicy {
        if (startToCloseTimeout == null || startToCloseTimeout.isZero() || startToCloseTimeout.isNegative())
            throw new IllegalArgumentException("Activity start-to-close timeout must be positive.");
        if (maximumAttempts < 0) throw new IllegalArgumentException("Maximum attempts cannot be negative.");
        if (initialInterval != null && (initialInterval.isZero() || initialInterval.isNegative()))
            throw new IllegalArgumentException("Initial retry interval must be positive.");
        if (maximumInterval != null && (maximumInterval.isZero() || maximumInterval.isNegative()))
            throw new IllegalArgumentException("Maximum retry interval must be positive.");
        if (initialInterval != null && maximumInterval != null && maximumInterval.compareTo(initialInterval) < 0)
            throw new IllegalArgumentException("Maximum retry interval cannot be less than the initial interval.");
    }
}
