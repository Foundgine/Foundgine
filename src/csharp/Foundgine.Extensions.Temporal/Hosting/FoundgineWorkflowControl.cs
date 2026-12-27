using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Workflows;
using Temporalio.Client;
using Temporalio.Exceptions;

namespace Foundgine.Extensions.Temporal.Hosting;

/// <summary><paramref name="Process"/> is only populated while the workflow is running.</summary>
public sealed record FoundgineWorkflowDescription(string TemporalStatus, FoundgineProcessStatus? Process);

/// <summary>Operations on an existing workflow. Every method reports a missing workflow instead of throwing.</summary>
public interface IFoundgineWorkflowControl
{
    Task<FoundgineWorkflowDescription?> DescribeAsync(string workflowId, CancellationToken cancellationToken = default);
    Task<bool> SignalDecisionAsync(string workflowId, FoundgineApprovalDecision decision, CancellationToken cancellationToken = default);
    Task<bool> CancelAsync(string workflowId, CancellationToken cancellationToken = default);
}

public sealed class FoundgineTemporalWorkflowControl(ITemporalClient client) : IFoundgineWorkflowControl
{
    public async Task<FoundgineWorkflowDescription?> DescribeAsync(string workflowId, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var handle = client.GetWorkflowHandle<FoundgineProcessWorkflow>(workflowId);
        try
        {
            var description = await handle.DescribeAsync().ConfigureAwait(false);
            FoundgineProcessStatus? process = null;
            if (description.Status == Temporalio.Api.Enums.V1.WorkflowExecutionStatus.Running)
                process = await handle.QueryAsync(wf => wf.GetStatus()).ConfigureAwait(false);
            return new(description.Status.ToString(), process);
        }
        catch (RpcException ex) when (ex.Code == RpcException.StatusCode.NotFound)
        {
            return null;
        }
    }

    public async Task<bool> SignalDecisionAsync(
        string workflowId, FoundgineApprovalDecision decision, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        try
        {
            await client.GetWorkflowHandle<FoundgineProcessWorkflow>(workflowId)
                .SignalAsync(wf => wf.DecideAsync(decision)).ConfigureAwait(false);
            return true;
        }
        catch (RpcException ex) when (ex.Code == RpcException.StatusCode.NotFound)
        {
            return false;
        }
    }

    public async Task<bool> CancelAsync(string workflowId, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        try
        {
            await client.GetWorkflowHandle<FoundgineProcessWorkflow>(workflowId).CancelAsync().ConfigureAwait(false);
            return true;
        }
        catch (RpcException ex) when (ex.Code == RpcException.StatusCode.NotFound)
        {
            return false;
        }
    }
}
