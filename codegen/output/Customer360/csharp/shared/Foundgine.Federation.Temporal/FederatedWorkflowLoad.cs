using System.Security.Claims;
using Foundgine.Extensions.Temporal.Hosting;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;
using Temporalio.Client;

namespace Foundgine.Federation.Temporal;

/// <summary>Reports how many tasks a workflow is processing right now, so the router can measure availability.</summary>
public interface IWorkflowLoadProbe
{
    Task<int> RunningAsync(string tenantId, string workflow, CancellationToken cancellationToken = default);
}

/// <summary>
/// Counts the tenant's running Temporal executions of one workflow, using the deterministic workflow id
/// (<c>{prefix}/{tenant}/{workflow}/{businessKey}</c>). Requires Temporal visibility with STARTS_WITH on WorkflowId.
/// </summary>
public sealed class TemporalWorkflowLoadProbe(ITemporalClient client, IFoundgineWorkflowStarter starter) : IWorkflowLoadProbe
{
    public async Task<int> RunningAsync(string tenantId, string workflow, CancellationToken cancellationToken = default)
    {
        // The starter validates the segments; the trailing business key is dropped to leave the per-workflow prefix.
        var prefix = starter.WorkflowId(tenantId, workflow, "x")[..^1].Replace("'", "\\'");
        var count = await client.CountWorkflowsAsync($"ExecutionStatus = 'Running' AND WorkflowId STARTS_WITH '{prefix}'")
            .ConfigureAwait(false);
        return checked((int)count.Count);
    }
}

public sealed record FederatedWorkflowLoad(string Name, int? Running);
public sealed record FederatedEntryLoad(string Name, IReadOnlyList<string> Routes);
public sealed record FederatedLoadReport(string Tenant, IReadOnlyList<FederatedEntryLoad> Entries, IReadOnlyList<FederatedWorkflowLoad> Workflows);

public static class FederatedWorkflowLoadEndpoints
{
    /// <summary>
    /// Exposes GET /federation/load: the tasks each workflow is processing for the caller's tenant right now.
    /// A workflow whose load cannot be read reports null rather than failing the whole report.
    /// </summary>
    public static IEndpointRouteBuilder MapFederatedWorkflowLoad(this IEndpointRouteBuilder endpoints,
        string tenantClaimType = "tenant_id", string authorizationPolicy = "")
    {
        ArgumentNullException.ThrowIfNull(endpoints);
        var route = endpoints.MapGet("/federation/load", async Task<IResult> (
            HttpContext http, FederationDefinition federation, IWorkflowLoadProbe probe, CancellationToken cancellationToken) =>
        {
            if (http.User.Identity?.IsAuthenticated != true) return Results.Unauthorized();
            var tenant = http.User.FindFirst(tenantClaimType)?.Value;
            if (string.IsNullOrWhiteSpace(tenant)) return Results.Forbid();

            var workflows = new List<FederatedWorkflowLoad>();
            foreach (var workflow in federation.Workflows)
                workflows.Add(new FederatedWorkflowLoad(workflow.Name, await FederatedLoad.TryReadAsync(probe, tenant, workflow.Name, cancellationToken).ConfigureAwait(false)));
            var entries = federation.Entries.Select(entry => new FederatedEntryLoad(entry.Name, entry.Routes)).ToArray();
            return Results.Ok(new FederatedLoadReport(tenant, entries, workflows));
        });
        if (string.IsNullOrWhiteSpace(authorizationPolicy)) route.RequireAuthorization();
        else route.RequireAuthorization(authorizationPolicy);
        return endpoints;
    }
}

internal static class FederatedLoad
{
    /// <summary>Unknown (null) when the probe fails; the router then treats the workflow as busiest.</summary>
    public static async Task<int?> TryReadAsync(IWorkflowLoadProbe probe, string tenant, string workflow, CancellationToken cancellationToken)
    {
        try { return await probe.RunningAsync(tenant, workflow, cancellationToken).ConfigureAwait(false); }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested) { throw; }
        catch (Exception) { return null; }
    }
}
