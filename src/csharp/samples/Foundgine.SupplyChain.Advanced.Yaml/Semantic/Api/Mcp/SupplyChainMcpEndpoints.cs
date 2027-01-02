using Foundgine.Providers.Tools.MCP;
using Foundgine.SupplyChain.Advanced.Yaml.Mutation;
using Microsoft.AspNetCore.Builder;
using Microsoft.Extensions.DependencyInjection;
using ModelContextProtocol.Server;

/// <summary>Registers and maps the Advanced Supply Chain MCP transport endpoints.</summary>
public static class SupplyChainMcpEndpoints
{
    public static IServiceCollection AddSupplyChainMcp(this IServiceCollection services)
    {
        services.AddMcpServer()
            .WithHttpTransport(options => options.Stateless = true)
            .WithTools<SupplyChainMcpTools>()
            .WithTools<FoundgineIntentMcpTools>()
            .WithTools<FoundgineMutationMcpTools>();
        return services;
    }

    public static WebApplication MapSupplyChainMcp(this WebApplication app)
    {
        app.MapMcp("/mcp");
        return app;
    }
}
