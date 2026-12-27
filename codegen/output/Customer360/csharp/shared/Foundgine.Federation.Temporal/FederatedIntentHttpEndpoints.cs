using System.Security.Claims;
using System.Text;
using System.Text.Json;
using Foundgine.Extensions.Temporal.Hosting;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Mvc;
using Microsoft.AspNetCore.Routing;

namespace Foundgine.Federation.Temporal;

/// <summary>Maps the authenticated application boundary for submitting natural-language federation intents.</summary>
public static class FederatedIntentHttpEndpoints
{
    /// <summary>
    /// Exposes POST /federation/intents. Tenant and initiator are read from the authenticated principal,
    /// never from the request body; the original bearer token is passed to the trusted caller-claims resolver.
    /// Responses and size limits follow <c>MapFoundgineWorkflowIntents</c>: <c>{ workflowId, alreadyExisted }</c> on
    /// success and <c>{ error }</c> for a refused request.
    /// </summary>
    public static IEndpointRouteBuilder MapFederatedIntentSubmission(
        this IEndpointRouteBuilder endpoints,
        string tenantClaimType = "tenant_id",
        string initiatorClaimType = ClaimTypes.NameIdentifier,
        string authorizationPolicy = "")
    {
        ArgumentNullException.ThrowIfNull(endpoints);
        ArgumentException.ThrowIfNullOrWhiteSpace(tenantClaimType);
        ArgumentException.ThrowIfNullOrWhiteSpace(initiatorClaimType);

        var route = endpoints.MapPost("/federation/intents", async Task<IResult> (
            FederatedIntentHttpRequest request,
            HttpContext http,
            [FromServices] FederatedIntentSubmissionService submission,
            CancellationToken cancellationToken) =>
        {
            if (http.User.Identity?.IsAuthenticated != true)
                return Results.Unauthorized();

            var tenant = http.User.FindFirst(tenantClaimType)?.Value;
            var initiator = http.User.FindFirst(initiatorClaimType)?.Value
                ?? http.User.FindFirst("sub")?.Value;
            if (string.IsNullOrWhiteSpace(tenant) || string.IsNullOrWhiteSpace(initiator))
                return Results.Forbid();

            if (string.IsNullOrWhiteSpace(request.BusinessKey) || string.IsNullOrWhiteSpace(request.Intent) ||
                request.Payload.ValueKind is JsonValueKind.Undefined or JsonValueKind.Null)
                return Results.BadRequest(new { error = "businessKey, intent and payload are required." });

            if (Encoding.UTF8.GetByteCount(request.Intent) > FoundgineTemporalOperations.MaxIntentBytes)
                return Results.BadRequest(new { error = $"An intent of at most {FoundgineTemporalOperations.MaxIntentBytes} bytes is required." });
            if (Encoding.UTF8.GetByteCount(request.Payload.GetRawText()) > FoundgineTemporalOperations.DefaultMaxPayloadBytes)
                return Results.BadRequest(new { error = "Payload too large." });

            var authorization = http.Request.Headers.Authorization.ToString();
            const string bearerPrefix = "Bearer ";
            var bearer = authorization.StartsWith(bearerPrefix, StringComparison.OrdinalIgnoreCase)
                ? authorization[bearerPrefix.Length..].Trim()
                : null;

            FederatedIntentSubmissionResult result;
            try
            {
                result = await submission.SubmitAsync(tenant, initiator, request.BusinessKey,
                    request.Intent, request.Payload.GetRawText(), bearer, http.TraceIdentifier,
                    cancellationToken: cancellationToken).ConfigureAwait(false);
            }
            catch (ArgumentException ex)
            {
                return Results.BadRequest(new { error = ex.Message });
            }

            return ToHttpResult(result, http.Response);
        });

        if (string.IsNullOrWhiteSpace(authorizationPolicy)) route.RequireAuthorization();
        else route.RequireAuthorization(authorizationPolicy);
        return endpoints;
    }

    internal static IResult ToHttpResult(FederatedIntentSubmissionResult result, HttpResponse response)
    {
        if (result.Status == "DENIED")
            return Results.Forbid();
        if (result.Status != "STARTED")
            return Results.UnprocessableEntity(new { error = result.Message });

        var started = result.Workflow!;
        var location = $"/federation/workflows/{Uri.EscapeDataString(started.WorkflowId)}";
        var body = new { started.WorkflowId, started.AlreadyExisted };
        if (!started.AlreadyExisted)
            return Results.Accepted(location, body);
        response.Headers.Location = location;
        return Results.Ok(body);
    }
}

/// <summary>Untrusted intent input. Identity, tenant and caller claims are deliberately excluded.</summary>
public sealed record FederatedIntentHttpRequest(string BusinessKey, string Intent, JsonElement Payload);
