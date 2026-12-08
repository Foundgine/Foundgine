using Crm.Api.Application;
using Foundgine.Providers.Tools.MCP;

namespace Crm.Api.Infrastructure;

/// <summary>
/// The CRM's Foundgine MCP server (<c>POST /mcp</c>, streamable HTTP, stateless). The Foundgine adapter exposes
/// capability discovery and read-intent execution. When Temporal is enabled, the submission tool starts the
/// deterministic GroundedIntentWorkflow and the resolution tool can only signal a candidate from that workflow's
/// own tenant-scoped snapshot. Foundgine's general mutation tools are deliberately NOT registered.
/// Tenant and caller never come from MCP arguments. <see cref="FoundgineMcpTools"/> takes the host's
/// <c>ISecurityExecutionContextProvider</c> (the Keycloak provider registered by <c>AddCrmIdentity</c>), which builds the
/// context from the validated bearer token of the HTTP request; Foundgine fails closed when there is none.
/// </summary>
public static class McpExtensions
{
    public const string Route = "/mcp";

    public static bool McpEnabled(this IConfiguration configuration) => configuration.GetValue<bool>("Mcp:Enabled");

    public static IServiceCollection AddCrmMcp(this IServiceCollection services, bool groundedIntentEnabled = false)
    {
        // Stateless: no MCP session to hijack, and the per-request scope (and so the per-request Keycloak context) is
        // what constructs FoundgineMcpTools (constructor injection of IFoundgine and ISecurityExecutionContextProvider).
        var server = services.AddMcpServer(o => o.ServerInfo = new() { Name = "crm-foundgine", Version = "1.1.0" })
            .WithHttpTransport(o => o.Stateless = true)
            .WithTools<FoundgineMcpTools>();
        if (groundedIntentEnabled)
            server.WithTools<GroundedIntentMcpTools>();
        return services;
    }

    /// <summary>The endpoint requires <c>crm.read</c>; the clarification resolver additionally requires <c>crm.write</c>.</summary>
    public static IEndpointConventionBuilder MapCrmMcp(this WebApplication app) =>
        app.MapMcp(Route).RequireAuthorization(CrmRoles.ReadPolicy);
}
