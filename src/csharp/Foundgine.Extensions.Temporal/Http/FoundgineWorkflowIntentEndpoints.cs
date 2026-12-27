using System.Text.Json;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Extensions.Temporal.Hosting;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;
using Microsoft.Extensions.DependencyInjection;

namespace Foundgine.Extensions.Temporal.Http;

public static class FoundgineWorkflowIntentEndpointExtensions
{
    /// <summary>
    /// Maps POST <c>{path}</c> with <c>{ "intent": "...", "businessKey": "...", "payload": { } }</c>. Needs
    /// <c>AddFoundgineTemporal</c>, a registered <see cref="IFoundgineWorkflowIntentPlanner"/> and authorization.
    /// </summary>
    public static IEndpointRouteBuilder MapFoundgineWorkflowIntents(
        this IEndpointRouteBuilder endpoints, string path = "/foundgine/workflow-intents",
        int maxPayloadBytes = FoundgineTemporalOperations.DefaultMaxPayloadBytes)
    {
        ArgumentNullException.ThrowIfNull(endpoints);
        endpoints.MapPost(path, (RequestDelegate)(ctx => SubmitAsync(ctx, maxPayloadBytes))).RequireAuthorization();
        return endpoints;
    }

    private static async Task SubmitAsync(HttpContext ctx, int maxPayloadBytes)
    {
        var services = ctx.RequestServices;
        var caller = services.GetRequiredService<ISecurityExecutionContextProvider>().GetSecurityExecutionContext();
        if (string.IsNullOrWhiteSpace(caller?.Tenant))
        {
            await WriteAsync(ctx, 403, new { error = "An authenticated caller with a tenant is required." }).ConfigureAwait(false);
            return;
        }

        var operations = ActivatorUtilities.CreateInstance<FoundgineTemporalOperations>(services);
        try
        {
            var limit = maxPayloadBytes + FoundgineTemporalOperations.MaxIntentBytes + 4096;
            using var buffer = new MemoryStream();
            var chunk = new byte[8192];
            int read;
            while ((read = await ctx.Request.Body.ReadAsync(chunk, ctx.RequestAborted).ConfigureAwait(false)) > 0)
            {
                if (buffer.Length + read > limit) throw new FoundgineWorkflowRequestException("Payload too large.");
                buffer.Write(chunk, 0, read);
            }

            using var body = JsonDocument.Parse(buffer.ToArray());
            var root = body.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
                throw new FoundgineWorkflowRequestException("Request body must be a JSON object.");

            var result = await operations.SubmitIntentAsync(
                Text(root, "intent"), Text(root, "businessKey"),
                root.TryGetProperty("payload", out var payload) ? payload.GetRawText() : null,
                maxPayloadBytes, ctx.RequestAborted).ConfigureAwait(false);

            await WriteAsync(ctx, result.AlreadyExisted ? 200 : 202,
                new { result.WorkflowId, result.AlreadyExisted }).ConfigureAwait(false);
        }
        catch (JsonException)
        {
            await WriteAsync(ctx, 400, new { error = "Request body must be a JSON object." }).ConfigureAwait(false);
        }
        catch (FoundgineWorkflowRequestException ex)
        {
            await WriteAsync(ctx, 400, new { error = ex.Message }).ConfigureAwait(false);
        }
    }

    private static string Text(JsonElement root, string name) =>
        root.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString()! : string.Empty;

    private static Task WriteAsync(HttpContext ctx, int status, object body)
    {
        ctx.Response.StatusCode = status;
        return ctx.Response.WriteAsJsonAsync(body, ctx.RequestAborted);
    }
}
