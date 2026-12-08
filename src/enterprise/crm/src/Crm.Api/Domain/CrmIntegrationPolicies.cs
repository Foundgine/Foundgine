using System.Security.Claims;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization;
using Crm.Api.Application;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Crm.Api.Domain;

/// <summary>A policy and the execution context (trusted actor values) it needs, for one integration and one tenant.</summary>
public sealed record CrmIntegrationPolicy(ISemanticAuthorizationPolicy Policy, ExecutionContext Context);

/// <summary>
/// One authorization policy per integration, all compiled from the same fluent CRM declaration
/// (<see cref="CrmAuthorizationConfiguration"/>) but not tied to each other: the Temporal activities have their own policy
/// and their own principal, independent of the HTTP host policy and of any HTTP request. A new integration (MCP, a second
/// worker) adds its own method here with its own role.
/// </summary>
public static class CrmIntegrationPolicies
{
    /// <summary>The Temporal activities: role <see cref="CrmRoles.Orchestrator"/>, tenant taken from the activity request.</summary>
    public static CrmIntegrationPolicy Temporal(string tenantId)
    {
        if (string.IsNullOrWhiteSpace(tenantId)) throw new UnauthorizedAccessException("A tenant is required.");
        var principal = new ClaimsPrincipal(new ClaimsIdentity(
            [new Claim(ClaimTypes.Role, CrmRoles.Orchestrator), new Claim("tenant_id", tenantId)],
            "FoundgineTemporal", ClaimTypes.Name, ClaimTypes.Role));
        var model = CrmOpenIntentBoundary.Authorization;
        return new CrmIntegrationPolicy(model.CreatePolicy(() => principal), model.CreateExecutionContext(principal));
    }
}
