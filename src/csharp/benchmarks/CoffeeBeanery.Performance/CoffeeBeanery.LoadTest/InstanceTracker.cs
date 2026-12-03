using System.Collections.Concurrent;

/// <summary>
/// Counts which API replica answered, using the X-Foundgine-Instance response header the benchmark API sets.
/// A scale-out measurement is only meaningful if traffic really reached every replica; the loader prints this
/// after each phase so an unbalanced or single-replica run is obvious in the log.
/// </summary>
static class InstanceTracker
{
    private static readonly ConcurrentDictionary<string, long> Counts = new(StringComparer.Ordinal);

    public static void Observe(HttpResponseMessage response)
    {
        if (!response.Headers.TryGetValues("X-Foundgine-Instance", out var values))
            return;

        var instance = values.FirstOrDefault();
        if (!string.IsNullOrEmpty(instance))
            Counts.AddOrUpdate(instance, 1, static (_, n) => n + 1);
    }

    public static void Reset() => Counts.Clear();

    public static string Describe()
    {
        if (Counts.IsEmpty)
            return "none reported (target does not send X-Foundgine-Instance)";

        var total = Counts.Values.Sum();
        var parts = Counts
            .OrderBy(x => x.Key, StringComparer.Ordinal)
            .Select(x => $"{x.Key}={x.Value * 100.0 / total:F0}%");
        return $"{Counts.Count} ({string.Join(", ", parts)})";
    }
}
