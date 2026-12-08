using System.Text.Json.Serialization;
using Foundgine.Workflow;
using OrderToCash.Workflow;
using Temporalio.Common;
using Temporalio.Workflows;

namespace Foundgine.Workflow.Temporal;

/// <summary>The wire names are pinned: the Java adapter's <c>CustomerFulfilmentWorkflow.Input</c> record reads these exact names.</summary>
public sealed record CustomerFulfilmentInput(
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("correlationId")] string CorrelationId,
    [property: JsonPropertyName("customerId")] int CustomerId);

/// <summary>The open-intent read request both domains accept on <c>foundgine.intent.read</c> (contracts/schemas/open-intent-fragment.v1.json).</summary>
public sealed record FragmentRequest(
    [property: JsonPropertyName("schemaVersion")] int SchemaVersion,
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("correlationId")] string? CorrelationId,
    [property: JsonPropertyName("fragmentId")] string FragmentId,
    [property: JsonPropertyName("intent")] IReadOnlyDictionary<string, object> Intent);

public sealed record FragmentData(
    [property: JsonPropertyName("count")] int Count,
    [property: JsonPropertyName("rows")] List<Dictionary<string, object?>> Rows);

public sealed record FragmentResult([property: JsonPropertyName("data")] FragmentData Data);

/// <summary>
/// The workflow adds only the I/O: planning and stitching are pure calls into Foundgine.Workflow. The model is built from
/// metadata compiled into the worker, so replay sees what the first execution saw; a change to that metadata is a workflow
/// versioning change (use <c>Workflow.Patched</c> or a new workflow type). The tenant comes from the input, which the caller
/// takes from the authenticated identity; it is never part of a plan.
/// </summary>
[Workflow]
public sealed class CustomerFulfilmentWorkflow
{
    public const string ReadActivity = "foundgine.intent.read";
    private static readonly WorkflowModel Model = OrderToCashWorkflowModel.Create();

    [WorkflowRun]
    public async Task<StitchedResult> RunAsync(CustomerFulfilmentInput input)
    {
        StitchSession session;
        try
        {
            var graph = OrderToCashWorkflowModel.CustomerFulfilment(Model, input.CustomerId);
            session = new StitchSession(Model, graph);
        }
        catch (StitchingException e)
        {
            throw new ApplicationFailureException(e.Message, "InvalidPlan", nonRetryable: true);
        }

        while (!session.IsComplete)
        {
            var wave = session.Next();
            if (wave.Count == 0) throw new ApplicationFailureException("The plan cannot make progress.", "StitchStalled", nonRetryable: true);

            // A wave is every read whose parent has answered; the reads run in parallel.
            var answers = await Workflow.WhenAllAsync(wave.Select(read => Workflow.ExecuteActivityAsync<FragmentResult>(
                ReadActivity,
                [new FragmentRequest(1, input.TenantId, input.CorrelationId, read.NodeId, read.ToIntent())],
                new ActivityOptions
                {
                    TaskQueue = read.TaskQueue,
                    StartToCloseTimeout = TimeSpan.FromSeconds(30),
                    RetryPolicy = new RetryPolicy { MaximumAttempts = 3, NonRetryableErrorTypes = ["IntentRejected", "Unauthorized"] }
                })));

            // A StitchingException here is a domain answering outside the contract: retrying the same answer cannot fix it,
            // so it ends the workflow (a bare exception would only fail the workflow task and be retried forever).
            try
            {
                for (var i = 0; i < wave.Count; i++)
                    session.Accept(wave[i], new DomainReadResponse(wave[i].NodeId, RowsOf(wave[i].NodeId, answers[i])));
            }
            catch (StitchingException e)
            {
                throw new ApplicationFailureException(e.Message, "StitchRejected", nonRetryable: true);
            }
        }

        return session.Result();
    }

    private static IReadOnlyDictionary<string, object?>[] RowsOf(string nodeId, FragmentResult? result)
    {
        if (result?.Data?.Rows is not { } rows) throw new StitchingException($"Read {nodeId} answered without a rows list.");
        if (rows.Any(r => r is null)) throw new StitchingException($"Read {nodeId} answered a row that is not an object.");
        return rows.Select(r => (IReadOnlyDictionary<string, object?>)r).ToArray();
    }
}
