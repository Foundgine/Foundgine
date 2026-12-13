using Temporalio.Common;
using Temporalio.Workflows;

namespace Foundgine.Federation.Stitching;

using Workflow = Temporalio.Workflows.Workflow;

public sealed record StitchingInput(
    int IntervalSeconds = 2,
    int ReconcileMinutes = 15,     // services.yaml composition.reconciliation.interval
    int CyclesPerRun = 100,
    DateTime? LastReconciledUtc = null);

/// <summary>
/// Long-running stitching loop of the composite owner. Initial load and reconciliation ask the owning services for snapshots;
/// every cycle applies their events to the composite, expires incomplete waits and publishes the composite's own events.
/// The workflow only schedules: all I/O is in activities, and all state is in the service's database and Kafka offsets.
/// </summary>
[Workflow(Name)]
public class StitchingWorkflow
{
    public const string Name = "customer-health-stitching";   // the generator writes <service>-stitching here
    public const string WorkflowId = Name;
    public const string TaskQueue = Name;

    private bool reconcileRequested;
    private bool stopRequested;

    [WorkflowSignal]
    public Task ReconcileAsync()
    {
        reconcileRequested = true;
        return Task.CompletedTask;
    }

    [WorkflowSignal]
    public Task StopAsync()
    {
        stopRequested = true;
        return Task.CompletedTask;
    }

    [WorkflowRun]
    public async Task RunAsync(StitchingInput input)
    {
        var options = new ActivityOptions
        {
            StartToCloseTimeout = TimeSpan.FromMinutes(2),
            RetryPolicy = new RetryPolicy { InitialInterval = TimeSpan.FromSeconds(1), MaximumInterval = TimeSpan.FromMinutes(1) },
        };
        var lastReconciled = input.LastReconciledUtc;

        for (var cycle = 0; cycle < input.CyclesPerRun && !stopRequested && !Workflow.ContinueAsNewSuggested; cycle++)
        {
            // null = never loaded: this is the initial load.
            if (reconcileRequested || lastReconciled is null
                || Workflow.UtcNow - lastReconciled >= TimeSpan.FromMinutes(input.ReconcileMinutes))
            {
                reconcileRequested = false;
                await Workflow.ExecuteActivityAsync((StitchingActivities a) => a.RequestSnapshotsAsync(), options);
                lastReconciled = Workflow.UtcNow;
            }

            await Workflow.ExecuteActivityAsync((StitchingActivities a) => a.StitchBatch(), options);
            await Workflow.ExecuteActivityAsync((StitchingActivities a) => a.CheckCompleteness(), options);
            await Workflow.ExecuteActivityAsync((StitchingActivities a) => a.PublishCompositeEvents(), options);

            await Workflow.WaitConditionAsync(() => reconcileRequested || stopRequested, TimeSpan.FromSeconds(input.IntervalSeconds));
        }

        if (stopRequested) return;
        var next = input with { LastReconciledUtc = lastReconciled };
        throw Workflow.CreateContinueAsNewException((StitchingWorkflow w) => w.RunAsync(next));
    }
}
