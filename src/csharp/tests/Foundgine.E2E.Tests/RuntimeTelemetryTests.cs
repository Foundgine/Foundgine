using System.Diagnostics;
using System.Diagnostics.Metrics;
using Foundgine.Runtime.Diagnostics;
using Xunit;

namespace Foundgine.E2E.Tests;

/// <summary>Contract tests for <see cref="FoundgineRuntimeDiagnostics"/>: outcomes, sync-throw preservation, tag hygiene.</summary>
public sealed class RuntimeTelemetryTests
{
    private sealed record Measurement(string Instrument, long Value, Dictionary<string, object?> Tags);

    /// <summary>
    /// The meter and activity source are process-wide statics and this assembly runs test classes in parallel, so
    /// executions from unrelated tests (the engine and mutation E2E tests all go through Observe) reach every listener.
    /// Pass a private <paramref name="operation"/> name to see only this test's own measurements and activities.
    /// </summary>
    private static (List<Measurement> Counters, List<Activity> Activities, IDisposable Scope) Listen(string? operation = null)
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
            if (operation is not null && !Equals(map.GetValueOrDefault("operation"), operation))
                return;
            lock (counters) counters.Add(new Measurement(instrument.Name, value, map));
        });
        meters.Start();

        var activityListener = new ActivityListener
        {
            ShouldListenTo = source => source.Name == FoundgineRuntimeDiagnostics.Name,
            Sample = (ref ActivityCreationOptions<ActivityContext> _) => ActivitySamplingResult.AllDataAndRecorded,
            ActivityStopped = activity =>
            {
                if (operation is not null && !Equals(activity.GetTagItem("foundgine.operation"), operation))
                    return;
                lock (activities) activities.Add(activity);
            }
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

    [Fact]
    public async Task Async_failure_is_classified_and_rethrown()
    {
        // Classification does not depend on the operation name, and a private one keeps the exact-count asserts below
        // from seeing concurrent "mutation" executions from the mutation E2E tests.
        var operation = "test_async_failure_" + Guid.NewGuid().ToString("N");
        var (counters, activities, scope) = Listen(operation);
        using (scope)
        {
            await Assert.ThrowsAsync<UnauthorizedAccessException>(() =>
                FoundgineRuntimeDiagnostics.Observe<int>(
                    operation,
                    async () => { await Task.Yield(); throw new UnauthorizedAccessException("tenant-secret detail"); }));
        }

        Assert.Equal("denied", Executions(counters).Tags["outcome"]);
        var activity = Assert.Single(activities);
        Assert.Equal(ActivityStatusCode.Error, activity.Status);
        Assert.Equal(typeof(UnauthorizedAccessException).FullName, activity.GetTagItem("error.type"));
        Assert.DoesNotContain("tenant-secret", activity.StatusDescription ?? string.Empty);
    }

    [Fact]
    public void Synchronous_throw_is_preserved_not_wrapped_in_a_task()
    {
        var operation = "test_sync_throw_" + Guid.NewGuid().ToString("N");
        var (counters, _, scope) = Listen(operation);
        Task<int>? returned = null;
        Exception? thrown;
        using (scope)
        {
            // Assert.ThrowsAsync would also pass for a faulted Task, which is exactly what this test must rule out:
            // the exception has to come out of the Observe call itself, and no Task may be returned.
            thrown = Record.Exception(() =>
            {
                returned = FoundgineRuntimeDiagnostics.Observe<int>(
                    operation,
                    () => throw new InvalidOperationException("sync"));
            });
        }

        Assert.IsType<InvalidOperationException>(thrown);
        Assert.Null(returned);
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
