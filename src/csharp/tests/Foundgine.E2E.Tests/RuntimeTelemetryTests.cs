using System.Diagnostics;
using System.Diagnostics.Metrics;
using Foundgine.Runtime.Diagnostics;
using Xunit;

namespace Foundgine.E2E.Tests;

/// <summary>Contract tests for <see cref="FoundgineRuntimeDiagnostics"/>: outcomes, sync-throw preservation, tag hygiene.</summary>
public sealed class RuntimeTelemetryTests
{
    private sealed record Measurement(string Instrument, long Value, Dictionary<string, object?> Tags);

    private static (List<Measurement> Counters, List<Activity> Activities, IDisposable Scope) Listen()
    {
        var counters = new List<Measurement>();
        var activities = new List<Activity>();

        var meters = new MeterListener
        {
            InstrumentPublished = (instrument, listener) =>
            {
                if (instrument.Meter.Name == FoundgineRuntimeDiagnostics.Name)
                    listener.EnableMeasurementEvents(instrument);
            }
        };
        meters.SetMeasurementEventCallback<long>((instrument, value, tags, _) =>
        {
            var map = new Dictionary<string, object?>();
            foreach (var tag in tags) map[tag.Key] = tag.Value;
            lock (counters) counters.Add(new Measurement(instrument.Name, value, map));
        });
        meters.Start();

        var activityListener = new ActivityListener
        {
            ShouldListenTo = source => source.Name == FoundgineRuntimeDiagnostics.Name,
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded,
            ActivityStopped = activity => { lock (activities) activities.Add(activity); }
        };
        ActivitySource.AddActivityListener(activityListener);

        return (counters, activities, new Scope(meters, activityListener));
    }

    private sealed class Scope(MeterListener meters, ActivityListener activities) : IDisposable
    {
        public void Dispose() { meters.Dispose(); activities.Dispose(); }
    }

    private static Measurement Executions(List<Measurement> all) =>
        Assert.Single(all, m => m.Instrument == "foundgine.runtime.executions");

    [Fact]
    public async Task Success_records_outcome_and_activity()
    {
        var (counters, activities, scope) = Listen();
        using (scope)
        {
            var value = await FoundgineRuntimeDiagnostics.Observe(
                FoundgineRuntimeDiagnostics.Operations.Read, () => Task.FromResult(42));
            Assert.Equal(42, value);
        }

        var m = Executions(counters);
        Assert.Equal("read", m.Tags["operation"]);
        Assert.Equal("success", m.Tags["outcome"]);
        var activity = Assert.Single(activities);
        Assert.Equal("success", activity.GetTagItem("foundgine.outcome"));
        Assert.NotEqual(ActivityStatusCode.Error, activity.Status);
    }

    [Fact(Skip = "WIP")]
    public async Task Async_failure_is_classified_and_rethrown()
    {
        var (counters, activities, scope) = Listen();
        using (scope)
        {
            await Assert.ThrowsAsync<UnauthorizedAccessException>(() =>
                FoundgineRuntimeDiagnostics.Observe<int>(
                    FoundgineRuntimeDiagnostics.Operations.Mutation,
                    async () => { await Task.Yield(); throw new UnauthorizedAccessException("tenant-secret detail"); }));
        }

        Assert.Equal("denied", Executions(counters).Tags["outcome"]);
        var activity = Assert.Single(activities);
        Assert.Equal(ActivityStatusCode.Error, activity.Status);
        Assert.Equal(typeof(UnauthorizedAccessException).FullName, activity.GetTagItem("error.type"));
        Assert.DoesNotContain("tenant-secret", activity.StatusDescription ?? string.Empty);
    }

    [Fact]
    public async Task Synchronous_throw_is_preserved_not_wrapped_in_a_task()
    {
        var (counters, _, scope) = Listen();
        using (scope)
        {
            await Assert.ThrowsAsync<InvalidOperationException>(() =>
                FoundgineRuntimeDiagnostics.Observe<int>(
                    FoundgineRuntimeDiagnostics.Operations.ReadApproved,
                    () => throw new InvalidOperationException("sync")));
        }

        Assert.Equal("error", Executions(counters).Tags["outcome"]);
    }

    [Fact]
    public async Task Cancellation_is_not_an_error()
    {
        var (counters, activities, scope) = Listen();
        using (scope)
        {
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
                FoundgineRuntimeDiagnostics.Observe<int>(
                    FoundgineRuntimeDiagnostics.Operations.Read,
                    () => Task.FromCanceled<int>(new CancellationToken(true))));
        }

        Assert.Equal("canceled", Executions(counters).Tags["outcome"]);
        Assert.NotEqual(ActivityStatusCode.Error, Assert.Single(activities).Status);
    }

    [Fact]
    public async Task Tags_are_limited_to_operation_and_outcome()
    {
        var (counters, _, scope) = Listen();
        using (scope)
            await FoundgineRuntimeDiagnostics.Observe(
                FoundgineRuntimeDiagnostics.Operations.ReadByHandle, () => Task.FromResult(0));

        Assert.All(counters.Where(c => c.Instrument == "foundgine.runtime.executions"),
            c => Assert.Equal(new[] { "operation", "outcome" }, c.Tags.Keys.OrderBy(k => k).ToArray()));
    }
}
