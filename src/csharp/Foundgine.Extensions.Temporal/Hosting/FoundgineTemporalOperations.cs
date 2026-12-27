using System.Text;
using System.Text.Json;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Extensions.Temporal.Contracts;

namespace Foundgine.Extensions.Temporal.Hosting;

/// <summary>A refused workflow request. The message is safe to show to the caller.</summary>
public sealed class FoundgineWorkflowRequestException(string message) : Exception(message);

/// <summary>
/// The workflow operations shared by the MCP and GraphQL adapters, with the rules of the HTTP endpoints: tenant and
/// subject come only from the host <see cref="ISecurityExecutionContextProvider"/>, and workflow ids are built from
/// the authenticated tenant.
/// </summary>
public sealed class FoundgineTemporalOperations(
    IFoundgineWorkflowStarter starter, IFoundgineWorkflowControl control, ISecurityExecutionContextProvider security,
    IFoundgineWorkflowIntentPlanner? planner = null)
{
    public const int MaxIntentBytes = 64 * 1024;
    public const int DefaultMaxPayloadBytes = 64 * 1024;

    public async Task<FoundgineWorkflowStartResult> StartAsync(
        string process, string businessKey, string? payloadJson, int maxPayloadBytes, CancellationToken cancellationToken)
    {
        var (caller, tenant) = Caller();
        var payload = string.IsNullOrWhiteSpace(payloadJson) ? "{}" : payloadJson;
        if (Encoding.UTF8.GetByteCount(payload) > maxPayloadBytes)
            throw new FoundgineWorkflowRequestException("Payload too large.");
        try { using var _ = JsonDocument.Parse(payload); }
        catch (JsonException) { throw new FoundgineWorkflowRequestException("The payload must be valid JSON."); }

        WorkflowId(tenant, process, businessKey);
        try
        {
            return await starter.StartAsync(
                new FoundgineWorkflowStartRequest(tenant, caller.Subject, process, businessKey, payload),
                cancellationToken).ConfigureAwait(false);
        }
        catch (ArgumentException ex)
        {
            throw new FoundgineWorkflowRequestException(ex.Message);
        }
    }

    public async Task<(string WorkflowId, FoundgineWorkflowDescription Description)> StatusAsync(
        string process, string businessKey, CancellationToken cancellationToken)
    {
        var (_, tenant) = Caller();
        var id = WorkflowId(tenant, process, businessKey);
        var description = await control.DescribeAsync(id, cancellationToken).ConfigureAwait(false);
        return description is null ? throw NotFound() : (id, description);
    }

    public async Task CancelAsync(string process, string businessKey, CancellationToken cancellationToken)
    {
        var (_, tenant) = Caller();
        if (!await control.CancelAsync(WorkflowId(tenant, process, businessKey), cancellationToken).ConfigureAwait(false))
            throw NotFound();
    }

    /// <summary><c>canDecide</c> is the host rule for who may approve or reject. The workflow still applies its own initiator rule.</summary>
    public async Task DecideAsync(
        string process, string businessKey, string step, bool approved, string? reason,
        Func<SecurityExecutionContext, bool> canDecide, CancellationToken cancellationToken)
    {
        ArgumentNullException.ThrowIfNull(canDecide);
        var (caller, tenant) = Caller();
        if (!canDecide(caller)) throw new FoundgineWorkflowRequestException("The caller is not an eligible approver.");
        if (string.IsNullOrWhiteSpace(step)) throw new FoundgineWorkflowRequestException("Step is required.");

        var id = WorkflowId(tenant, process, businessKey);
        // DecidedBy is stamped from the trusted context, never from the request.
        var decision = new FoundgineApprovalDecision(step, approved, reason, caller.Subject);
        if (!await control.SignalDecisionAsync(id, decision, cancellationToken).ConfigureAwait(false))
            throw NotFound();
    }

    /// <summary>Starts a workflow from an open intent that the host's planner grounds into a plan.</summary>
    public async Task<FoundgineWorkflowStartResult> SubmitIntentAsync(
        string intent, string businessKey, string? payloadJson, int maxPayloadBytes, CancellationToken cancellationToken)
    {
        var (caller, tenant) = Caller();
        if (planner is null) throw new FoundgineWorkflowRequestException("Workflow intents are not configured.");
        if (string.IsNullOrWhiteSpace(intent) || Encoding.UTF8.GetByteCount(intent) > MaxIntentBytes)
            throw new FoundgineWorkflowRequestException($"An intent of at most {MaxIntentBytes} bytes is required.");
        var payload = string.IsNullOrWhiteSpace(payloadJson) ? "{}" : payloadJson;
        if (Encoding.UTF8.GetByteCount(payload) > maxPayloadBytes)
            throw new FoundgineWorkflowRequestException("Payload too large.");

        var planned = await planner.PlanAsync(intent, caller, cancellationToken).ConfigureAwait(false)
            ?? throw new FoundgineWorkflowRequestException("The intent could not be planned.");
        try
        {
            return await starter.StartFederatedAsync(
                new FoundgineFederatedWorkflowStartRequest(
                    tenant, caller.Subject, planned.Process, businessKey, payload, planned.Plan),
                cancellationToken).ConfigureAwait(false);
        }
        catch (ArgumentException ex)
        {
            throw new FoundgineWorkflowRequestException(ex.Message);
        }
    }

    private (SecurityExecutionContext Caller, string Tenant) Caller()
    {
        var context = security.GetSecurityExecutionContext();
        return context is null || string.IsNullOrWhiteSpace(context.Tenant)
            ? throw new FoundgineWorkflowRequestException("An authenticated caller with a tenant is required.")
            : (context, context.Tenant);
    }

    private string WorkflowId(string tenant, string process, string businessKey)
    {
        try { return starter.WorkflowId(tenant, process, businessKey); }
        catch (ArgumentException ex) { throw new FoundgineWorkflowRequestException(ex.Message); }
    }

    private static FoundgineWorkflowRequestException NotFound() => new("Workflow not found.");
}
