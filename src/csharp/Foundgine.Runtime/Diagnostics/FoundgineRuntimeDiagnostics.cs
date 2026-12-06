using System.Diagnostics;
using System.Diagnostics.Metrics;

namespace Foundgine.Runtime.Diagnostics;

/// <summary>
/// OpenTelemetry-compatible diagnostics for query and mutation execution, built on the .NET
/// <see cref="ActivitySource"/> and <see cref="Meter"/> APIs. No OpenTelemetry SDK dependency is required:
/// hosts opt in by subscribing their SDK to <see cref="Name"/> (see <c>AddFoundgineInstrumentation</c> in the samples).
/// <para>
/// Cardinality and privacy: tags are limited to the operation kind and a fixed outcome vocabulary.
/// Tenants, subjects, entity names, filters and row values are never emitted.
/// </para>
/// </summary>
public static class FoundgineRuntimeDiagnostics
{
    public const string Name = "Foundgine.Runtime";
    public const string Version = "1.0.0";

    public static ActivitySource ActivitySource { get; } = new(Name, Version);
    public static Meter Meter { get; } = new(Name, Version);

    /// <summary>Operation kinds (low cardinality by design).</summary>
    public static class Operations
    {
        public const string Read = "read";
        public const string ReadApproved = "read_approved";
        public const string ReadByHandle = "read_by_handle";
        public const string Mutation = "mutation";
        public const string MutationApproved = "mutation_approved";
    }

    /// <summary>Outcome vocabulary: success | denied | canceled | error.</summary>
    public static class Outcomes
    {
        public const string Success = "success";
        public const string Denied = "denied";
        public const string Canceled = "canceled";
        public const string Error = "error";
    }

    private static readonly Counter<long> Executions =
        Meter.CreateCounter<long>("foundgine.runtime.executions", "{execution}",
            "Completed semantic executions by operation and outcome.");

    private static readonly Histogram<double> Duration =
        Meter.CreateHistogram<double>("foundgine.runtime.execution.duration", "ms",
            "End-to-end execution duration, including authorization, planning and provider dispatch.");

    private static readonly UpDownCounter<long> InFlight =
        Meter.CreateUpDownCounter<long>("foundgine.runtime.executions.active", "{execution}",
            "Executions currently in flight.");

    /// <summary>
    /// Observes an execution. Synchronous throws from <paramref name="execute"/> (authorization, lowering and trust
    /// failures surface synchronously by design) are recorded and rethrown unchanged, so wrapping never alters
    /// exception timing or type.
    /// </summary>
    internal static Task<T> Observe<T>(string operation, Func<Task<T>> execute)
    {
        var activity = ActivitySource.StartActivity("foundgine.execute", ActivityKind.Internal);
        activity?.SetTag("foundgine.operation", operation);
        var started = Stopwatch.GetTimestamp();
        var operationTag = new KeyValuePair<string, object?>("operation", operation);
        InFlight.Add(1, operationTag);

        Task<T> task;
        try
        {
            task = execute();
        }
        catch (Exception failure)
        {
            Finish(operation, activity, started, failure);
            throw;
        }

        return Complete(task, operation, activity, started);
    }

    private static async Task<T> Complete<T>(Task<T> task, string operation, Activity? activity, long started)
    {
        try
        {
            var result = await task.ConfigureAwait(false);
            Finish(operation, activity, started, failure: null);
            return result;
        }
        catch (Exception failure)
        {
            Finish(operation, activity, started, failure);
            throw;
        }
    }

    private static void Finish(string operation, Activity? activity, long started, Exception? failure)
    {
        var outcome = Classify(failure);
        var elapsedMs = Stopwatch.GetElapsedTime(started).TotalMilliseconds;
        var tags = new TagList { { "operation", operation }, { "outcome", outcome } };

        Executions.Add(1, tags);
        Duration.Record(elapsedMs, tags);
        InFlight.Add(-1, new KeyValuePair<string, object?>("operation", operation));

        if (activity is null)
            return;

        activity.SetTag("foundgine.outcome", outcome);
        if (failure is not null && outcome != Outcomes.Canceled)
        {
            // Only the exception type is recorded: messages can carry schema or tenant detail.
            activity.SetStatus(ActivityStatusCode.Error);
            activity.SetTag("error.type", failure.GetType().FullName);
        }
        activity.Dispose();
    }

    private static string Classify(Exception? failure) => failure switch
    {
        null => Outcomes.Success,
        OperationCanceledException => Outcomes.Canceled,
        UnauthorizedAccessException => Outcomes.Denied,
        _ => Outcomes.Error,
    };
}
