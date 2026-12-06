namespace Foundgine.Runtime.Recovery;

/// <summary>
/// Timing for distributed mutation-recovery ownership. The lease is renewed continuously by a heartbeat for as long as
/// recovery work (including a long provider reconciliation) is running; it is never renewed only "just before" a write.
/// </summary>
public sealed record MutationRecoveryLeaseOptions
{
    public static MutationRecoveryLeaseOptions Default { get; } = new();

    /// <summary>How long one successful acquire or renewal keeps ownership. Default 2 minutes.</summary>
    public TimeSpan Duration { get; init; } = TimeSpan.FromMinutes(2);

    /// <summary>Time between renewals while healthy. Default <see cref="Duration"/> / 3.</summary>
    public TimeSpan? HeartbeatInterval { get; init; }

    /// <summary>
    /// Safety window before the lease's worst-case expiry. When no renewal has been confirmed for
    /// <c>Duration - SafetyMargin</c> (measured on the local monotonic clock from the start of the last confirmed
    /// renewal call) the worker stops believing it owns recovery. Default min(Duration / 10, 5 s).
    /// </summary>
    public TimeSpan? SafetyMargin { get; init; }

    /// <summary>Delay before retrying a renewal that failed with a transient error. Default 1 s (never above the heartbeat interval).</summary>
    public TimeSpan RetryDelay { get; init; } = TimeSpan.FromSeconds(1);

    public TimeSpan EffectiveHeartbeatInterval => HeartbeatInterval ?? Duration / 3;

    public TimeSpan EffectiveSafetyMargin
        => SafetyMargin ?? TimeSpan.FromTicks(Math.Min(Duration.Ticks / 10, TimeSpan.FromSeconds(5).Ticks));

    public TimeSpan EffectiveRetryDelay
        => RetryDelay < EffectiveHeartbeatInterval ? RetryDelay : EffectiveHeartbeatInterval;

    /// <summary>Time a worker may keep acting on a confirmed renewal: <c>Duration - SafetyMargin</c>.</summary>
    public TimeSpan EffectiveValidity => Duration - EffectiveSafetyMargin;

    /// <summary>Throws <see cref="ArgumentException"/> when the timing cannot keep ownership safe.</summary>
    public MutationRecoveryLeaseOptions Validate()
    {
        if (Duration <= TimeSpan.Zero)
            throw new ArgumentException("Recovery lease duration must be positive.", nameof(Duration));
        var margin = EffectiveSafetyMargin;
        if (margin < TimeSpan.Zero || margin >= Duration)
            throw new ArgumentException("Recovery lease safety margin must be in [0, duration).", nameof(SafetyMargin));
        var interval = EffectiveHeartbeatInterval;
        if (interval <= TimeSpan.Zero || interval >= Duration - margin)
            throw new ArgumentException("Recovery heartbeat interval must be positive and shorter than duration minus the safety margin.", nameof(HeartbeatInterval));
        if (RetryDelay <= TimeSpan.Zero)
            throw new ArgumentException("Recovery heartbeat retry delay must be positive.", nameof(RetryDelay));
        return this;
    }
}
