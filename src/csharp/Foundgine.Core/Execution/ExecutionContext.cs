namespace Foundgine.Core.Execution;

/// <summary>Runtime values supplied to an already-planned execution.
/// Semantic planning remains independent of these values. A deadline is an
/// execution-time security boundary and is never part of semantic plan shape.</summary>
public sealed record ExecutionContext(
    IReadOnlyDictionary<string, object?>? Values = null)
{
    public const string VersionFenceVersionKey = "foundgine.version.fence.version";
    public const string VersionFenceEpochKey = "foundgine.version.fence.epoch";
    /// <summary>Opaque distributed lease identity used to reject expired or released mutation leases.</summary>
    public const string VersionFenceLeaseIdKey = "foundgine.version.fence.lease-id";
    public bool HasVersionFence => EffectiveValues.ContainsKey(VersionFenceVersionKey)
        || EffectiveValues.ContainsKey(VersionFenceEpochKey)
        || EffectiveValues.ContainsKey(VersionFenceLeaseIdKey);
    public string? VersionFenceVersion => EffectiveValues.TryGetValue(VersionFenceVersionKey, out var value) ? value as string : null;
    public long? VersionFenceEpoch => EffectiveValues.TryGetValue(VersionFenceEpochKey, out var value) && value is not null
        ? Convert.ToInt64(value, System.Globalization.CultureInfo.InvariantCulture) : null;
    public string? VersionFenceLeaseId => EffectiveValues.TryGetValue(VersionFenceLeaseIdKey, out var value) ? value as string : null;

    public ExecutionContext WithValues(IReadOnlyDictionary<string, object?> additional)
    {
        var merged = EffectiveValues.ToDictionary(item => item.Key, item => item.Value, StringComparer.Ordinal);
        foreach (var item in additional) merged[item.Key] = item.Value;
        return this with { Values = merged };
    }

    public IReadOnlyDictionary<string, object?> EffectiveValues => Values ?? EmptyValues;

    /// <summary>Absolute UTC deadline after which execution must not commit or complete successfully.</summary>
    public DateTimeOffset? DeadlineUtc { get; init; }

    private static readonly IReadOnlyDictionary<string, object?> EmptyValues =
        new Dictionary<string, object?>(StringComparer.Ordinal);

    public bool TryGetValue(string path, out object? value) =>
        EffectiveValues.TryGetValue(path, out value);

    public void EnsureWithinDeadline(DateTimeOffset? now = null)
    {
        if (DeadlineUtc is { } deadline && (now ?? DateTimeOffset.UtcNow) >= deadline)
            throw new TimeoutException($"Execution deadline '{deadline:O}' has expired.");
    }

    public CancellationTokenSource CreateDeadlineCancellationSource(CancellationToken callerToken)
    {
        EnsureWithinDeadline();
        var cts = CancellationTokenSource.CreateLinkedTokenSource(callerToken);
        if (DeadlineUtc is { } deadline)
        {
            var remaining = deadline - DateTimeOffset.UtcNow;
            if (remaining <= TimeSpan.Zero)
            {
                cts.Cancel();
            }
            else
            {
                cts.CancelAfter(remaining);
            }
        }

        return cts;
    }
}
