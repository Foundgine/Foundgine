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
    /// Every listener is therefore filtered to a private <paramref name="operation"/> name, so it sees only this test's own
    /// measurements and activities. None of the behaviour under test depends on which operation name is used.
    /// </summary>
    private static (List<Measurement> Counters, List<Activity> Activities, IDisposable Scope) Listen(string operation)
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
            if (!Equals(map.GetValueOrDefault("operation"), operation))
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
                if (!Equals(activity.GetTagItem("foundgine.operation"), operation))
                    return;
                lock (activities) activities.Add(activity);
            }
        };
        ActivitySource.AddActivityListener(activityListener);

        return (counters, activities, new Scope(meters, activityListener));
    }

    private static string PrivateOperation() => "test_" + Guid.NewGuid().ToString("N");

    private sealed class Scope(MeterListener meters, ActivityListener activities) : IDisposable
    {
        public void Dispose() { meters.Dispose(); activities.Dispose(); }
    }

    private static Measurement Executions(List<Measurement> all) =>
        Assert.Single(all, m => m.Instrument == "foundgine.runtime.executions");

    [Fact]
    public async Task Success_records_outcome_and_activity()
    {
        var operation = PrivateOperation();
        var (counters, activities, scope) = Listen(operation);
        using (scope)
        {
            var value = await FoundgineRuntimeDiagnostics.Observe(
                operation, () => Task.FromResult(42));
            Assert.Equal(42, value);
        }

        var m = Executions(counters);
        Assert.Equal(operation, m.Tags["operation"]);
        Assert.Equal("success", m.Tags["outcome"]);
        var activity = Assert.Single(activities);
        Assert.Equal("success", activity.GetTagItem("foundgine.outcome"));
        Assert.NotEqual(ActivityStatusCode.Error, activity.Status);
    }

    [Fact]
    public async Task Async_failure_is_classified_and_rethrown()
    {
        var operation = PrivateOperation();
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
        var operation = PrivateOperation();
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
        var operation = PrivateOperation();
        var (counters, activities, scope) = Listen(operation);
        using (scope)
        {
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
                FoundgineRuntimeDiagnostics.Observe<int>(
                    operation,
                    () => Task.FromCanceled<int>(new CancellationToken(true))));
        }

        Assert.Equal("canceled", Executions(counters).Tags["outcome"]);
        Assert.NotEqual(ActivityStatusCode.Error, Assert.Single(activities).Status);
    }

    [Fact]
    public async Task Tags_are_limited_to_operation_and_outcome()
    {
        var operation = PrivateOperation();
        var (counters, _, scope) = Listen(operation);
        using (scope)
            await FoundgineRuntimeDiagnostics.Observe(
                operation, () => Task.FromResult(0));

        Assert.Equal(new[] { "operation", "outcome" }, Executions(counters).Tags.Keys.OrderBy(k => k).ToArray());
    }
}
