package com.foundgine.runtime.recovery;

import java.time.Duration;
import java.util.Objects;

/**
 * Timing for distributed mutation-recovery ownership. The lease is renewed continuously by a heartbeat for as long as
 * recovery work (including a long provider reconciliation) runs; it is never renewed only just before a write.
 *
 * @param duration          how long one successful acquire or renewal keeps ownership (default 2 minutes)
 * @param heartbeatInterval time between healthy renewals; null means duration / 3
 * @param safetyMargin      window before worst-case expiry in which the worker stops believing it owns recovery;
 *                          null means min(duration / 10, 5 s)
 * @param retryDelay        delay before retrying a renewal that failed transiently (never above the heartbeat interval)
 */
public record MutationRecoveryLeaseOptions(Duration duration, Duration heartbeatInterval, Duration safetyMargin,
        Duration retryDelay) {
    private static final MutationRecoveryLeaseOptions DEFAULTS =
            new MutationRecoveryLeaseOptions(Duration.ofMinutes(2), null, null, Duration.ofSeconds(1));

    public MutationRecoveryLeaseOptions {
        Objects.requireNonNull(duration, "duration");
        Objects.requireNonNull(retryDelay, "retryDelay");
        if (duration.isZero() || duration.isNegative())
            throw new IllegalArgumentException("Recovery lease duration must be positive.");
        Duration margin = safetyMargin != null ? safetyMargin : defaultMargin(duration);
        if (margin.isNegative() || margin.compareTo(duration) >= 0)
            throw new IllegalArgumentException("Recovery lease safety margin must be in [0, duration).");
        Duration interval = heartbeatInterval != null ? heartbeatInterval : duration.dividedBy(3);
        if (interval.isZero() || interval.isNegative() || interval.compareTo(duration.minus(margin)) >= 0)
            throw new IllegalArgumentException(
                    "Recovery heartbeat interval must be positive and shorter than duration minus the safety margin.");
        if (retryDelay.isZero() || retryDelay.isNegative())
            throw new IllegalArgumentException("Recovery heartbeat retry delay must be positive.");
    }

    public static MutationRecoveryLeaseOptions defaults() { return DEFAULTS; }

    public MutationRecoveryLeaseOptions withDuration(Duration d) {
        return new MutationRecoveryLeaseOptions(d, heartbeatInterval, safetyMargin, retryDelay);
    }

    public MutationRecoveryLeaseOptions withHeartbeatInterval(Duration d) {
        return new MutationRecoveryLeaseOptions(duration, d, safetyMargin, retryDelay);
    }

    public MutationRecoveryLeaseOptions withSafetyMargin(Duration d) {
        return new MutationRecoveryLeaseOptions(duration, heartbeatInterval, d, retryDelay);
    }

    public MutationRecoveryLeaseOptions withRetryDelay(Duration d) {
        return new MutationRecoveryLeaseOptions(duration, heartbeatInterval, safetyMargin, d);
    }

    public Duration effectiveHeartbeatInterval() { return heartbeatInterval != null ? heartbeatInterval : duration.dividedBy(3); }

    public Duration effectiveSafetyMargin() { return safetyMargin != null ? safetyMargin : defaultMargin(duration); }

    public Duration effectiveRetryDelay() {
        Duration i = effectiveHeartbeatInterval();
        return retryDelay.compareTo(i) < 0 ? retryDelay : i;
    }

    /** Time a worker may keep acting on a confirmed renewal: duration - safety margin. */
    public Duration effectiveValidity() { return duration.minus(effectiveSafetyMargin()); }

    private static Duration defaultMargin(Duration duration) {
        Duration tenth = duration.dividedBy(10);
        Duration five = Duration.ofSeconds(5);
        return tenth.compareTo(five) < 0 ? tenth : five;
    }
}
