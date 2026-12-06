namespace Foundgine.Runtime.Recovery;

/// <summary>
/// Scheduling of the background recovery worker. Independent of any ledger or provider technology; mutual exclusion
/// between replicas is decided per execution by the distributed recovery lease, not by these options.
/// </summary>
public sealed record MutationRecoveryWorkerOptions
{
    public static MutationRecoveryWorkerOptions Default { get; } = new();

    /// <summary>When false the worker does nothing. Default true.</summary>
    public bool Enabled { get; init; } = true;

    /// <summary>Wait between passes when the last pass found nothing more to do. Default 30 s.</summary>
    public TimeSpan PollInterval { get; init; } = TimeSpan.FromSeconds(30);

    /// <summary>Executions reconciled per pass. Default 50.</summary>
    public int BatchSize { get; init; } = 50;

    /// <summary>Executions reconciled in parallel within a pass; each takes its own distributed lease. Default 4.</summary>
    public int MaxConcurrency { get; init; } = 4;

    /// <summary>Most unresolved records read per pass while looking for eligible work, so deferred records cannot starve newer ones. Default 1000.</summary>
    public int MaxScan { get; init; } = 1_000;

    /// <summary>Longest wait after consecutive failed passes. Default 5 min.</summary>
    public TimeSpan MaxFailureBackoff { get; init; } = TimeSpan.FromMinutes(5);

    /// <summary>Longest deferral of one record the provider keeps answering "unknown" for. Default 15 min.</summary>
    public TimeSpan MaxRecordBackoff { get; init; } = TimeSpan.FromMinutes(15);

    /// <summary>Random spread (0..1) applied to waits so replicas do not poll in lockstep. Default 0.2.</summary>
    public double JitterFraction { get; init; } = 0.2;

    /// <summary>Throws <see cref="ArgumentException"/> when the scheduling is not usable.</summary>
    public MutationRecoveryWorkerOptions Validate()
    {
        if (PollInterval <= TimeSpan.Zero) throw new ArgumentException("PollInterval must be positive.", nameof(PollInterval));
        if (BatchSize is < 1 or > 1_000) throw new ArgumentException("BatchSize must be 1..1000.", nameof(BatchSize));
        if (MaxConcurrency is < 1 or > 64) throw new ArgumentException("MaxConcurrency must be 1..64.", nameof(MaxConcurrency));
        if (MaxScan < BatchSize || MaxScan > 100_000) throw new ArgumentException("MaxScan must be BatchSize..100000.", nameof(MaxScan));
        if (MaxFailureBackoff < PollInterval) throw new ArgumentException("MaxFailureBackoff must be >= PollInterval.", nameof(MaxFailureBackoff));
        if (MaxRecordBackoff < PollInterval) throw new ArgumentException("MaxRecordBackoff must be >= PollInterval.", nameof(MaxRecordBackoff));
        if (double.IsNaN(JitterFraction) || JitterFraction < 0 || JitterFraction > 1)
            throw new ArgumentException("JitterFraction must be 0..1.", nameof(JitterFraction));
        return this;
    }
}
