using System.Security.Claims;
using System.Text.Json;
using Foundgine.Extensions.Temporal.Configuration;
using Foundgine.Extensions.Temporal.Contracts;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Extensions.Temporal.Workflows;
using Foundgine.Federation;
using Temporalio.Api.Enums.V1;
using Temporalio.Client;
using Temporalio.Exceptions;

namespace Foundgine.Federation.Host;

/// <summary>Serves the Location returned by POST /federation/intents.</summary>
public static class WorkflowStatus
{
    public static IEndpointRouteBuilder MapFederatedWorkflowStatus(this IEndpointRouteBuilder routes)
    {
        routes.MapGet("/federation/workflows/{**workflowId}", GetAsync).RequireAuthorization();
        return routes;
    }

    private static async Task<IResult> GetAsync(string workflowId, ClaimsPrincipal user, FederationDefinition federation,
        IFoundgineWorkflowStarter starter, ITemporalClient client, FoundgineTemporalOptions options,
        CancellationToken cancellationToken)
    {
        var id = Uri.UnescapeDataString(workflowId);
        var tenant = user.FindFirst("tenant_id")?.Value;
        if (!IsOwnWorkflow(id, tenant, starter)) return Results.NotFound();

        var handle = client.GetWorkflowHandle<FoundgineProcessWorkflow>(id);
        try
        {
            var description = await handle.DescribeAsync().ConfigureAwait(false);
            if (description.Status == WorkflowExecutionStatus.Running)
                return Results.Ok(new { workflowId = id, status = "Running" });
            if (description.Status != WorkflowExecutionStatus.Completed)
                return Results.Ok(new { workflowId = id, status = description.Status.ToString() });

            var result = await handle.GetResultAsync<FoundgineProcessResult>().WaitAsync(cancellationToken).ConfigureAwait(false);
            // The workflow id carries the workflow the entry routed to, so the output entity follows that workflow.
            var entity = federation.Workflow(id.Split('/')[2])!.OutputEntity;
            // Another caller in the same tenant may hold fewer claims than the one who started the workflow.
            if (!MayRead(PrincipalCallerClaimsResolver.ClaimsOf(user), federation, result.Outputs, entity))
                return Results.Forbid();
            using var rows = JsonDocument.Parse(result.Outputs[entity]!);
            return Results.Ok(new { workflowId = id, status = result.Outcome, rows = rows.RootElement.Clone() });
        }
        catch (RpcException ex) when (ex.Code == RpcException.StatusCode.NotFound)
        {
            return Results.NotFound();
        }
    }

    private static bool IsOwnWorkflow(string id, string? tenant, IFoundgineWorkflowStarter starter)
    {
        var parts = id.Split('/');
        if (string.IsNullOrWhiteSpace(tenant) || parts.Length != 4 || parts[1] != tenant) return false;
        if (!GeneratedFederationCatalog.Workflows.Any(declared => declared.Name == parts[2])) return false;
        try { return starter.WorkflowId(tenant, parts[2], parts[3]) == id; }
        catch (ArgumentException) { return false; }
    }

    private static bool MayRead(IReadOnlySet<string> claims, FederationDefinition federation,
        IReadOnlyDictionary<string, string?> outputs, string outputEntity)
    {
        foreach (var (step, json) in outputs)
        {
            if (step == outputEntity || json is null) continue;
            using var envelopes = JsonDocument.Parse(json);
            foreach (var envelope in envelopes.RootElement.EnumerateArray())
            {
                var capability = federation.Domain(envelope.GetProperty("domain").GetString()!)
                    ?.Capability(envelope.GetProperty("capability").GetString()!);
                if (capability is null || !capability.RequiredClaims.All(claims.Contains)) return false;
            }
        }
        return true;
    }
}
