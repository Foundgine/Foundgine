using System.Text.RegularExpressions;
using Temporalio.Api.Enums.V1;
using Temporalio.Client;
using Temporalio.Exceptions;

namespace Foundgine.Federation.Stitching;

/// <summary>
/// Starts and reads mutation workflows. The workflow id holds the tenant, so one tenant cannot reach another's mutation. After
/// Temporal drops a closed execution (namespace retention) its id can run again; the owners' step ledger keeps that harmless.
/// </summary>
public sealed class TemporalMutationRunner(ITemporalClient client) : IMutationRunner
{
    private static readonly Regex Id = new(@"^[A-Za-z0-9._-]{1,64}\z", RegexOptions.Compiled | RegexOptions.CultureInvariant); // as MutationPlanner; no '/'

    public static string WorkflowId(string tenant, string mutationId) => $"{MutationWorkflow.Name}/{tenant}/{mutationId}";

    public async Task<bool> StartAsync(string tenant, MutationPlanner.Prepared prepared)
    {
        var id = WorkflowId(tenant, prepared.MutationId!);
        var input = new MutationInput(tenant, prepared.MutationId!, prepared.Mutation!, prepared.Fingerprint!,
            prepared.Steps.Select(s => new StepInput(s.Id, s.Service, s.Model, MutationPlanner.CanonicalData(s.Data))).ToList());
        try
        {
            await client.StartWorkflowAsync(
                (MutationWorkflow w) => w.RunAsync(input),
                new WorkflowOptions(id, MutationWorkflow.TaskQueue) { IdReusePolicy = WorkflowIdReusePolicy.RejectDuplicate });
            return true;
        }
        catch (WorkflowAlreadyStartedException)
        {
            var started = await client.GetWorkflowHandle<MutationWorkflow>(id).QueryAsync(w => w.Fingerprint());
            return prepared.Fingerprint == started;
        }
    }

    public async Task<Dictionary<string, object?>?> StatusAsync(string tenant, string mutationId)
    {
        if (!Id.IsMatch(mutationId)) return null;
        try
        {
            return await client.GetWorkflowHandle<MutationWorkflow>(WorkflowId(tenant, mutationId)).QueryAsync(w => w.Status());
        }
        catch (RpcException unknown) when (unknown.Code == RpcException.StatusCode.NotFound)
        {
            return null;
        }
    }
}
