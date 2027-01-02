using System.ComponentModel;
using System.Text;
using System.Text.Json;
using Foundgine.Runtime;
using ModelContextProtocol.Protocol;
using ModelContextProtocol.Server;

namespace Foundgine.SupplyChain.Advanced.Yaml.Mutation;

/// <summary>MCP transport adapter; all authorization, approval and execution stays in the application dispatcher.</summary>
[McpServerToolType]
public sealed class FoundgineMutationMcpTools(
    SupplyChainMutationDispatcher dispatcher,
    IFoundgineIntentPrincipalProvider principalProvider)
{
    public const int MaxMutationBytes = 65_536;
    [McpServerTool(Name = "foundgine_mutation")]
    [Description("Run a Supply Chain mutation using mode dry_run or execute_approved. execute is refused, and approval is not available over MCP: a person approves, and someone else executes. Caller identity is supplied by the authenticated host, never by tool arguments.")]
    public async Task<CallToolResult> Mutation(JsonElement mutation, string? correlationId = null,
        CancellationToken cancellationToken = default)
    {
        var principal = principalProvider.GetCurrentPrincipal();
        if (principal?.Identity?.IsAuthenticated != true) return Error("unauthenticated: An authenticated caller is required.");
        var json = mutation.ValueKind == JsonValueKind.String ? mutation.GetString()! : mutation.GetRawText();
        if (Encoding.UTF8.GetByteCount(json) > SupplyChainMutationDispatcher.MaxMutationBytes)
            return Error($"invalid_mutation: A mutation may not exceed {SupplyChainMutationDispatcher.MaxMutationBytes} bytes.");
        if (RequestsApproval(json))
            return Error("forbidden: Approval is not available over MCP. A person approves through the application.");
        var result = await dispatcher.DispatchJsonAsync(json, principal, correlationId, cancellationToken).ConfigureAwait(false);
        return result.Status is "denied" or "rejected" ? Error($"{result.ErrorCode}: {result.ErrorMessage}") :
            new CallToolResult { IsError = false, Content = [new TextContentBlock { Text = JsonSerializer.Serialize(result, new JsonSerializerOptions(JsonSerializerDefaults.Web)) }] };
    }

    private static bool RequestsApproval(string json)
    {
        try
        {
            using var document = JsonDocument.Parse(json);
            return document.RootElement.ValueKind == JsonValueKind.Object &&
                   document.RootElement.EnumerateObject().Any(p => p.Name == "mode" &&
                       p.Value.ValueKind == JsonValueKind.String &&
                       string.Equals(p.Value.GetString(), "approve", StringComparison.OrdinalIgnoreCase));
        }
        catch (JsonException)
        {
            return false; // the dispatcher reports invalid JSON
        }
    }

    private static CallToolResult Error(string message) => new() { IsError = true, Content = [new TextContentBlock { Text = message }] };
}
