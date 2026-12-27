using System.ComponentModel;
using System.Text.Json;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Extensions.Temporal.Hosting;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using ModelContextProtocol.Protocol;
using ModelContextProtocol.Server;

namespace Foundgine.Extensions.Temporal.Mcp;

public sealed record FoundgineTemporalMcpSettings(
    Func<SecurityExecutionContext, bool>? CanDecide, int MaxPayloadBytes);

[McpServerToolType]
public sealed class FoundgineTemporalMcpTools(FoundgineTemporalOperations operations, FoundgineTemporalMcpSettings settings)
{
    [McpServerTool(Name = "foundgine_workflow_start")]
    [Description("Start a workflow process. Starting the same business key again is safe.")]
    public Task<CallToolResult> Start(
        string process, string businessKey, JsonElement? payload = null, CancellationToken cancellationToken = default) =>
        FoundgineTemporalMcpResult.RunAsync(async () =>
        {
            var json = payload is { } value && value.ValueKind is not JsonValueKind.Undefined ? value.GetRawText() : null;
            var result = await operations.StartAsync(process, businessKey, json, settings.MaxPayloadBytes, cancellationToken)
                .ConfigureAwait(false);
            return new { result.WorkflowId, result.AlreadyExisted };
        });

    [McpServerTool(Name = "foundgine_workflow_status", ReadOnly = true)]
    [Description("Read the status of a workflow.")]
    public Task<CallToolResult> Status(string process, string businessKey, CancellationToken cancellationToken = default) =>
        FoundgineTemporalMcpResult.RunAsync(async () =>
        {
            var (id, description) = await operations.StatusAsync(process, businessKey, cancellationToken).ConfigureAwait(false);
            return new { WorkflowId = id, description.TemporalStatus, description.Process };
        });

    [McpServerTool(Name = "foundgine_workflow_cancel")]
    [Description("Request cancellation of a workflow.")]
    public Task<CallToolResult> Cancel(string process, string businessKey, CancellationToken cancellationToken = default) =>
        FoundgineTemporalMcpResult.RunAsync(async () =>
        {
            await operations.CancelAsync(process, businessKey, cancellationToken).ConfigureAwait(false);
            return new { Accepted = true };
        });
}

/// <summary>Registered only when the host supplies an approver check, because a model can call any tool it is offered.</summary>
[McpServerToolType]
public sealed class FoundgineTemporalDecisionMcpTool(
    FoundgineTemporalOperations operations, FoundgineTemporalMcpSettings settings)
{
    [McpServerTool(Name = "foundgine_workflow_decide")]
    [Description("Approve or reject a workflow step as the authenticated caller.")]
    public Task<CallToolResult> Decide(
        string process, string businessKey, string step, bool approved, string? reason = null,
        CancellationToken cancellationToken = default) =>
        FoundgineTemporalMcpResult.RunAsync(async () =>
        {
            var canDecide = settings.CanDecide
                ?? throw new FoundgineWorkflowRequestException("Workflow decisions are not enabled.");
            await operations.DecideAsync(process, businessKey, step, approved, reason, canDecide, cancellationToken)
                .ConfigureAwait(false);
            return new { Accepted = true };
        });
}

/// <summary>Registered only when the host accepts workflow intents and has a planner.</summary>
[McpServerToolType]
public sealed class FoundgineTemporalIntentMcpTool(
    FoundgineTemporalOperations operations, FoundgineTemporalMcpSettings settings)
{
    [McpServerTool(Name = "foundgine_workflow_intent")]
    [Description("Start a workflow from an open intent. The host grounds it into a plan.")]
    public Task<CallToolResult> Submit(
        string intent, string businessKey, JsonElement? payload = null, CancellationToken cancellationToken = default) =>
        FoundgineTemporalMcpResult.RunAsync(async () =>
        {
            var json = payload is { } value && value.ValueKind is not JsonValueKind.Undefined ? value.GetRawText() : null;
            var result = await operations.SubmitIntentAsync(
                intent, businessKey, json, settings.MaxPayloadBytes, cancellationToken).ConfigureAwait(false);
            return new { result.WorkflowId, result.AlreadyExisted };
        });
}

internal static class FoundgineTemporalMcpResult
{
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);

    public static async Task<CallToolResult> RunAsync<T>(Func<Task<T>> action)
    {
        try
        {
            var value = await action().ConfigureAwait(false);
            return new CallToolResult { Content = [new TextContentBlock { Text = JsonSerializer.Serialize(value, Json) }] };
        }
        catch (FoundgineWorkflowRequestException ex)
        {
            return Error(ex.Message);
        }
        catch (Exception ex) when (ex is not OperationCanceledException)
        {
            return Error("The workflow request could not be completed.");
        }
    }

    private static CallToolResult Error(string message) =>
        new() { IsError = true, Content = [new TextContentBlock { Text = message }] };
}

public static class FoundgineTemporalMcpServerBuilderExtensions
{
    /// <summary>
    /// Adds the start, status and cancel tools, and the decision tool only when <paramref name="canDecide"/> is given.
    /// Needs <c>AddFoundgineTemporal</c>, an <see cref="ISecurityExecutionContextProvider"/> and an authenticated transport.
    /// </summary>
    public static IMcpServerBuilder AddFoundgineTemporalTools(
        this IMcpServerBuilder builder, Func<SecurityExecutionContext, bool>? canDecide = null,
        int maxPayloadBytes = FoundgineTemporalOperations.DefaultMaxPayloadBytes, bool acceptIntents = false)
    {
        ArgumentNullException.ThrowIfNull(builder);
        builder.Services.TryAddScoped<FoundgineTemporalOperations>();
        builder.Services.AddSingleton(new FoundgineTemporalMcpSettings(canDecide, maxPayloadBytes));
        builder.WithTools<FoundgineTemporalMcpTools>();
        if (canDecide is not null) builder.WithTools<FoundgineTemporalDecisionMcpTool>();
        if (acceptIntents) builder.WithTools<FoundgineTemporalIntentMcpTool>();
        return builder;
    }
}
