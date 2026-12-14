using System.Text.Json.Serialization;
using Temporalio.Common;
using Temporalio.Exceptions;
using Temporalio.Workflows;

namespace Foundgine.Federation.Stitching;

using Workflow = Temporalio.Workflows.Workflow;

/// <summary>Input of one execution. No credential is ever part of it. The property names match the Java <c>MutationWorkflow.Input</c>.</summary>
public sealed record MutationInput(
    [property: JsonPropertyName("tenant")] string Tenant,
    [property: JsonPropertyName("mutationId")] string MutationId,
    [property: JsonPropertyName("mutation")] string Mutation,
    [property: JsonPropertyName("fingerprint")] string Fingerprint,
    [property: JsonPropertyName("steps")] List<StepInput> Steps);

/// <summary>
/// Runs <see cref="MutationSaga"/> durably: every owner call is an activity. One execution per (tenant, mutationId).
/// The type, query names, task queue and input names are those of the Java worker, so either language can run it.
/// </summary>
[Workflow(Name)]
public class MutationWorkflow
{
    public const string Name = "foundgine-mutation";
    public const string TaskQueue = Name;

    // An apply gives up after a few minutes and is compensated. A compensation keeps trying for about two hours before the
    // saga reports COMPENSATION_FAILED, and it keeps running when the workflow is cancelled. A refusal by the owner (4xx) is never retried.
    private readonly ActivityOptions applying = new()
    {
        StartToCloseTimeout = TimeSpan.FromSeconds(60),
        RetryPolicy = Retry(8, TimeSpan.FromSeconds(30)),
    };

    private readonly ActivityOptions compensating = new()
    {
        StartToCloseTimeout = TimeSpan.FromSeconds(60),
        RetryPolicy = Retry(30, TimeSpan.FromMinutes(5)),
        CancellationToken = CancellationToken.None, // detached: cancelling the workflow must not cancel the undo
    };

    private string? fingerprint;
    private Dictionary<string, object?> status = new() { ["status"] = "RUNNING" };

    private static RetryPolicy Retry(int attempts, TimeSpan maximumInterval) => new()
    {
        InitialInterval = TimeSpan.FromSeconds(1),
        MaximumInterval = maximumInterval,
        MaximumAttempts = attempts,
        NonRetryableErrorTypes = new[] { MutationActivities.RejectedType },
    };

    [WorkflowRun]
    public async Task<Dictionary<string, object?>> RunAsync(MutationInput input)
    {
        fingerprint = input.Fingerprint;
        status = new() { ["mutationId"] = input.MutationId, ["mutation"] = input.Mutation, ["status"] = "RUNNING" };

        var inputs = input.Steps.ToDictionary(s => s.Id, StringComparer.Ordinal);
        var steps = input.Steps.Select(s => new Step(s.Id, s.Service, s.Model, MutationPlanner.ParseData(s.Data))).ToList();
        status = await MutationSaga.RunAsync(new ActivityStepPort(inputs, applying, compensating),
            input.Tenant, input.MutationId, input.Mutation, steps);
        return status;
    }

    [WorkflowQuery("Fingerprint")]
    public string? Fingerprint() => fingerprint;

    /// <summary><c>{status: RUNNING}</c> until the saga has finished, then its result.</summary>
    [WorkflowQuery("Status")]
    public Dictionary<string, object?> Status() => status;

    private sealed class ActivityStepPort(Dictionary<string, StepInput> inputs, ActivityOptions applying, ActivityOptions compensating) : IStepPort
    {
        public Task<string> ApplyAsync(string tenant, string mutationId, Step step)
        {
            var input = inputs[step.Id];
            return Call(() => Workflow.ExecuteActivityAsync((MutationActivities a) => a.ApplyAsync(tenant, mutationId, input), applying));
        }

        public Task<bool> CompensateAsync(string tenant, string mutationId, Step step)
        {
            var input = inputs[step.Id];
            return Call(() => Workflow.ExecuteActivityAsync((MutationActivities a) => a.CompensateAsync(tenant, mutationId, input), compensating));
        }

        /// <summary>Replaces Temporal's wrapper with the owner's own reason, which is what the caller should read.</summary>
        private static async Task<T> Call<T>(Func<Task<T>> activity)
        {
            try
            {
                return await activity();
            }
            catch (ActivityFailureException failure) when (failure.InnerException is ApplicationFailureException reason)
            {
                throw new InvalidOperationException(reason.Message);
            }
        }
    }
}
