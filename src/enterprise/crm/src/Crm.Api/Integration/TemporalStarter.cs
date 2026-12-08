using Temporalio.Client;
using Temporalio.Exceptions;

namespace Crm.Api.Integration;

public sealed class TemporalOptions
{
    public bool Enabled { get; set; }
    public string Address { get; set; } = "localhost:7233";
    public string Namespace { get; set; } = "enterprise";
    public string OrchestrationTaskQueue { get; set; } = "orchestration";
    public string CustomerToCashTaskQueue { get; set; } = "crm-orchestration";
    public string CrmTaskQueue { get; set; } = "crm";
    /// <summary>Queue serving CustomerFulfilmentWorkflow; empty means <see cref="OrchestrationTaskQueue"/> (the Java worker).</summary>
    public string? FulfilmentTaskQueue { get; set; }
    /// <summary>Queue of the Foundgine process workflow (Keycloak admin operations); served by Crm.Worker.</summary>
    public string FoundgineTaskQueue { get; set; } = "foundgine";
}

public sealed class TemporalWorkflowStarter(Microsoft.Extensions.Options.IOptions<TemporalOptions> options)
    : IWorkflowStarter
{
    private readonly SemaphoreSlim _gate = new(1, 1);
    private ITemporalClient? _client;

    private async Task<ITemporalClient> ClientAsync()
    {
        if (_client is not null) return _client;
        await _gate.WaitAsync();
        try
        {
            return _client ??= await TemporalClient.ConnectAsync(
                new TemporalClientConnectOptions(options.Value.Address)
                {
                    Namespace = options.Value.Namespace,
                    // Injects the current trace context into workflow start headers (no-op when OpenTelemetry is off).
                    Interceptors = [new Temporalio.Extensions.OpenTelemetry.TracingInterceptor()]
                });
        }
        finally { _gate.Release(); }
    }

    // Memo is visible in Temporal; it carries ids only (never tokens): who asked, for which tenant, under which correlation id.
    private static Dictionary<string, object> Memo(string tenantId, string correlationId, string? initiator) => new()
    {
        ["correlationId"] = correlationId, ["tenantId"] = tenantId, ["initiator"] = initiator ?? "system:outbox"
    };

    public async Task StartCustomerOnboardingAsync(CustomerSyncDto dto, CancellationToken ct, string? initiator = null)
    {
        var client = await ClientAsync();
        var id = IntegrationNames.WorkflowId(dto.TenantId, dto.CrmCustomerId, dto.Attempt);
        try
        {
            await client.StartWorkflowAsync(IntegrationNames.OnboardingWorkflow, [dto],
                new WorkflowOptions(id, options.Value.OrchestrationTaskQueue)
                {
                    IdReusePolicy = Temporalio.Api.Enums.V1.WorkflowIdReusePolicy.RejectDuplicate,
                    Memo = Memo(dto.TenantId, dto.CorrelationId, initiator)
                });
        }
        catch (WorkflowAlreadyStartedException)
        {
            // Duplicate delivery: the workflow for this business key already exists.
        }
    }

    /// <summary>Starts the C# customer-to-cash parent; it starts the Java QuoteToOrderWorkflow as a child.</summary>
    public async Task StartQuoteToOrderAsync(QuoteAcceptedDto dto, CancellationToken ct, string? initiator = null)
    {
        var client = await ClientAsync();
        var quote = new QuoteAccepted(
            dto.SchemaVersion, dto.TenantId, dto.QuoteId, dto.OpportunityId, dto.CrmCustomerId,
            dto.ErpCustomerId, dto.CorrelationId, dto.Total,
            dto.Lines.Select(line => new QuoteLine(line.Sku, line.Description, line.Quantity, line.UnitPrice)).ToArray());
        var start = new CustomerToCashStart(
            1, dto.TenantId, dto.QuoteId, dto.OpportunityId, dto.CrmCustomerId,
            dto.CorrelationId, false, quote);
        try
        {
            await client.StartWorkflowAsync(CustomerToCashNames.Workflow, [start],
                new WorkflowOptions(CustomerToCashNames.WorkflowId(dto.TenantId, dto.QuoteId), options.Value.CustomerToCashTaskQueue)
                {
                    IdReusePolicy = Temporalio.Api.Enums.V1.WorkflowIdReusePolicy.RejectDuplicate,
                    Memo = Memo(dto.TenantId, dto.CorrelationId, initiator)
                });
        }
        catch (WorkflowAlreadyStartedException)
        {
            // Duplicate outbox delivery: the customer-to-cash parent already owns this quote.
        }
    }

    public async Task StartReturnProcessingAsync(ReturnRequestedDto dto, CancellationToken ct, string? initiator = null)
    {
        var client = await ClientAsync();
        try
        {
            await client.StartWorkflowAsync(FulfilmentIntegrationNames.ReturnProcessingWorkflow, [dto],
                new WorkflowOptions(FulfilmentIntegrationNames.ReturnWorkflowId(dto.TenantId, dto.ReturnId), options.Value.OrchestrationTaskQueue)
                {
                    IdReusePolicy = Temporalio.Api.Enums.V1.WorkflowIdReusePolicy.RejectDuplicate,
                    Memo = Memo(dto.TenantId, dto.CorrelationId, initiator)
                });
        }
        catch (WorkflowAlreadyStartedException)
        {
        }
    }


    /// <summary>
    /// Starts the Java GroundedIntentWorkflow. The request contains model-authored text plus tenant, correlation and
    /// initiator values supplied by the authenticated host. The initiator is required to bind clarification to the
    /// original caller; no token or warrant is sent to Temporal or placed in workflow history.
    /// </summary>
    public async Task<string> StartGroundedIntentAsync(
        string text, string tenantId, string correlationId, string initiator, CancellationToken ct)
    {
        if (string.IsNullOrWhiteSpace(text))
            throw new ArgumentException("Business intent text is required.", nameof(text));
        if (text.Length > 4000)
            throw new ArgumentException("Business intent text must not exceed 4,000 characters.", nameof(text));
        if (string.IsNullOrWhiteSpace(tenantId))
            throw new UnauthorizedAccessException("The authenticated token has no tenant.");
        if (string.IsNullOrWhiteSpace(initiator))
            throw new UnauthorizedAccessException("The authenticated token has no subject.");

        var client = await ClientAsync();
        var workflowId = $"GroundedIntent:{tenantId}:{correlationId}";
        var request = new GroundedIntentWorkflowRequest(text.Trim(), tenantId, correlationId, initiator);
        try
        {
            await client.StartWorkflowAsync("GroundedIntentWorkflow", [request],
                new WorkflowOptions(workflowId, options.Value.OrchestrationTaskQueue)
                {
                    IdReusePolicy = Temporalio.Api.Enums.V1.WorkflowIdReusePolicy.RejectDuplicate,
                    Memo = Memo(tenantId, correlationId, initiator)
                });
        }
        catch (WorkflowAlreadyStartedException)
        {
            // A repeated MCP request with the same HTTP correlation id resolves to the same workflow.
        }
        return workflowId;
    }

    /// <summary>Waits briefly for the initial CRM candidate activity so the MCP submission returns useful candidates.</summary>
    public async Task<GroundedIntentWorkflowStatus> WaitForGroundedIntentStatusAsync(
        string workflowId, CancellationToken ct)
    {
        GroundedIntentWorkflowStatus? status = null;
        for (var attempt = 0; attempt < 350; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            status = await GetGroundedIntentStatusAsync(workflowId, ct);
            if (status.Status is not ("STARTED" or "GROUNDING" or "RESOLVING" or "RUNNING"))
                return status;
            await Task.Delay(TimeSpan.FromMilliseconds(100), ct);
        }
        return status ?? throw new InvalidOperationException("The grounded-intent workflow did not become queryable.");
    }

    /// <summary>Queries the original Java workflow's recorded grounding/candidate snapshot.</summary>
    public async Task<GroundedIntentWorkflowStatus> GetGroundedIntentStatusAsync(
        string workflowId, CancellationToken ct)
    {
        var client = await ClientAsync();
        var handle = client.GetWorkflowHandle(workflowId);
        return await handle.QueryAsync<GroundedIntentWorkflowStatus>("status", Array.Empty<object?>());
    }

    /// <summary>Sends a signal to the existing workflow; it never starts a second stitch workflow.</summary>
    public async Task ResolveGroundedIntentAsync(
        string workflowId, GroundedIntentSelection selection, CancellationToken ct)
    {
        var client = await ClientAsync();
        var handle = client.GetWorkflowHandle(workflowId);
        await handle.SignalAsync("resolveBusinessIntent", new object?[] { selection });
    }

    public async Task<GroundedIntentWorkflowStatus> WaitForGroundedIntentCompletionAsync(
        string workflowId, CancellationToken ct)
    {
        GroundedIntentWorkflowStatus? status = null;
        for (var attempt = 0; attempt < 100; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            status = await GetGroundedIntentStatusAsync(workflowId, ct);
            if (status.Status is "COMPLETED" or "NO_MATCH" or "EXPIRED" or "UNSUPPORTED" or "FAILED")
                return status;
            await Task.Delay(TimeSpan.FromMilliseconds(100), ct);
        }
        return status ?? throw new InvalidOperationException("The workflow status could not be retrieved.");
    }

    public async Task<GroundedIntentWorkflowStatus> WaitForGroundedIntentResolutionAsync(
        string workflowId, string requestId, CancellationToken ct)
    {
        GroundedIntentWorkflowStatus? status = null;
        for (var attempt = 0; attempt < 40; attempt++)
        {
            ct.ThrowIfCancellationRequested();
            status = await GetGroundedIntentStatusAsync(workflowId, ct);
            if (string.Equals(status.LastResolution?.RequestId, requestId, StringComparison.Ordinal))
                return status;
            await Task.Delay(TimeSpan.FromMilliseconds(50), ct);
        }
        return status ?? throw new InvalidOperationException("The workflow did not acknowledge the clarification signal.");
    }
}
