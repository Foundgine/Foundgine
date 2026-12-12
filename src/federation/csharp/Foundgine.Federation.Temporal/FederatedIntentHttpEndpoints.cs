using System.Security.Claims;
using System.Text.Json;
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

            if (result.Status == "STARTED")
                return Results.Accepted($"/federation/workflows/{Uri.EscapeDataString(result.Workflow!.WorkflowId)}", result);
            if (result.Status == "DENIED")
                return Results.Forbid();
            return Results.UnprocessableEntity(result);
        });

        if (string.IsNullOrWhiteSpace(authorizationPolicy)) route.RequireAuthorization();
        else route.RequireAuthorization(authorizationPolicy);
        return endpoints;
    }
}

/// <summary>Untrusted intent input. Identity, tenant and caller claims are deliberately excluded.</summary>
public sealed record FederatedIntentHttpRequest(string BusinessKey, string Intent, JsonElement Payload);
