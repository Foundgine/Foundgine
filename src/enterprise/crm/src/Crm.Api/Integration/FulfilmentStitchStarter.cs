using System.Text.Json;
using System.Text.Json.Serialization;
using Crm.Api.Application;
using Microsoft.Extensions.Options;
using Temporalio.Client;
using Temporalio.Exceptions;

namespace Crm.Api.Integration;

/// <summary>What the stitch workflow receives (wire names pinned; both adapters read them). The tenant is the authenticated caller's, never a request value.</summary>
public sealed record FulfilmentStitchInput(
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("correlationId")] string CorrelationId,
    [property: JsonPropertyName("customerId")] int CustomerId);

/// <summary>
/// Starts <c>CustomerFulfilmentWorkflow</c> and waits for its stitched result: the customer, its ERP customer, open orders
/// with shipments and invoices. Read-only, so a run needs no compensation and an abandoned run only expires. The workflow
/// type name is the same in the Java and the C# adapter; <c>Temporal:FulfilmentTaskQueue</c> (default: the orchestration
/// queue, i.e. the Java worker) chooses which one serves it.
/// </summary>
public sealed class FulfilmentStitchStarter(IOptions<TemporalOptions> options)
{
    public const string Workflow = "CustomerFulfilmentWorkflow";

    private readonly SemaphoreSlim _gate = new(1, 1);
    private ITemporalClient? _client;

    private async Task<ITemporalClient> ClientAsync()
    {
        if (_client is not null) return _client;
        await _gate.WaitAsync();
        try
        {
            return _client ??= await TemporalClient.ConnectAsync(new TemporalClientConnectOptions(options.Value.Address)
            {
                Namespace = options.Value.Namespace,
                Interceptors = [new Temporalio.Extensions.OpenTelemetry.TracingInterceptor()]
            });
        }
        finally { _gate.Release(); }
    }

    public static string WorkflowId(string tenantId, int customerId, string correlationId) =>
        $"FulfilmentStitch:{tenantId}:{customerId}:{correlationId}";

    public static FulfilmentStitchInput Build(ITenantContext tenant, int customerId, string correlationId)
    {
        if (string.IsNullOrWhiteSpace(tenant.TenantId)) throw new UnauthorizedAccessException("The authenticated token has no tenant.");
        if (customerId < 1) throw new ArgumentException("customerId must be positive.");
        if (string.IsNullOrWhiteSpace(correlationId)) throw new ArgumentException("A correlation id is required.");
        return new FulfilmentStitchInput(tenant.TenantId, correlationId, customerId);
    }

    /// <summary>Starts one run (the correlation id makes the workflow id unique per request) and waits for it, up to <paramref name="timeout"/>.</summary>
    public async Task<JsonElement> RunAsync(FulfilmentStitchInput input, string initiator, TimeSpan timeout, CancellationToken ct)
    {
        var client = await ClientAsync();
        var queue = string.IsNullOrWhiteSpace(options.Value.FulfilmentTaskQueue)
            ? options.Value.OrchestrationTaskQueue : options.Value.FulfilmentTaskQueue;
        var handle = await client.StartWorkflowAsync(Workflow, [input],
            new WorkflowOptions(WorkflowId(input.TenantId, input.CustomerId, input.CorrelationId), queue)
            {
                IdReusePolicy = Temporalio.Api.Enums.V1.WorkflowIdReusePolicy.RejectDuplicate,
                ExecutionTimeout = timeout + TimeSpan.FromSeconds(5),
                // Ids only, never tokens: who asked, for which tenant, under which correlation id.
                Memo = new Dictionary<string, object>
                {
                    ["correlationId"] = input.CorrelationId, ["tenantId"] = input.TenantId, ["initiator"] = initiator
                }
            });
        using var wait = CancellationTokenSource.CreateLinkedTokenSource(ct);
        wait.CancelAfter(timeout);
        return await handle.GetResultAsync<JsonElement>(rpcOptions: new RpcOptions { CancellationToken = wait.Token });
    }

    /// <summary>
    /// Maps a failed run to an HTTP status and a stable error type (never the failure's message, which may carry domain
    /// detail). Unauthorized is the domain refusing the caller; the stitch failures are a domain answering outside the
    /// contract (502) or a plan that does not build (500); a wait that ran out is 504. Anything else is not mapped.
    /// </summary>
    public static bool TryMapFailure(Exception e, out int status, out string error)
    {
        for (Exception? x = e; x is not null; x = x.InnerException)
        {
            if (x is ApplicationFailureException af)
            {
                error = string.IsNullOrEmpty(af.ErrorType) ? "WorkflowFailed" : af.ErrorType;
                status = error switch
                {
                    "Unauthorized" => StatusCodes.Status403Forbidden,
                    "IntentRejected" => StatusCodes.Status422UnprocessableEntity,
                    "InvalidPlan" => StatusCodes.Status500InternalServerError,
                    _ => StatusCodes.Status502BadGateway
                };
                return true;
            }
        }
        if (e is WorkflowFailedException) { status = StatusCodes.Status502BadGateway; error = "WorkflowFailed"; return true; }
        if (e is OperationCanceledException) { status = StatusCodes.Status504GatewayTimeout; error = "Timeout"; return true; }
        status = 0; error = "";
        return false;
    }
}
