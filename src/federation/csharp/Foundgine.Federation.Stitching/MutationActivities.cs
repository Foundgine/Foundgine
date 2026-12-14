using System.Text.Json.Serialization;
using Temporalio.Activities;
using Temporalio.Exceptions;

namespace Foundgine.Federation.Stitching;

/// <summary>
/// One step as it is kept in workflow history. <c>Data</c> is canonical JSON text, so that decimals are not turned into
/// doubles by the payload converter. The property names match the Java <c>MutationWorkflow.StepInput</c>.
/// </summary>
public sealed record StepInput(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("service")] string Service,
    [property: JsonPropertyName("model")] string Model,
    [property: JsonPropertyName("data")] string Data);

/// <summary>The owner calls of a mutation. Both are idempotent for one (mutation, step), so Temporal may retry them.</summary>
public sealed class MutationActivities(IStepPort port)
{
    /// <summary>Error type of an owner's refusal (4xx): the workflow's retry policy never retries it.</summary>
    public const string RejectedType = "StepRejected";

    [Activity("ApplyMutationStep")]
    public Task<string> ApplyAsync(string tenant, string mutationId, StepInput step) =>
        Guard(() => port.ApplyAsync(tenant, mutationId, ToStep(step)));

    [Activity("CompensateMutationStep")]
    public Task<bool> CompensateAsync(string tenant, string mutationId, StepInput step) =>
        Guard(() => port.CompensateAsync(tenant, mutationId, ToStep(step)));

    private static Step ToStep(StepInput input) => new(input.Id, input.Service, input.Model, MutationPlanner.ParseData(input.Data));

    private static async Task<T> Guard<T>(Func<Task<T>> call)
    {
        try
        {
            return await call();
        }
        catch (StepRejectedException rejected)
        {
            throw new ApplicationFailureException(rejected.Message, rejected, errorType: RejectedType, nonRetryable: true);
        }
    }
}
