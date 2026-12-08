using Crm.Api.Application;
using Crm.Api.Integration;
using Microsoft.AspNetCore.Authorization;
using ModelContextProtocol.Server;
using System.ComponentModel;
using System.Security.Claims;

namespace Crm.Api.Infrastructure;

/// <summary>
/// MCP entry points for grounded business intent. All identity is derived from the validated Keycloak principal.
/// Candidate IDs are selectors only; the CRM activity still enforces tenant scope and each domain authorizes its read.
/// </summary>
[McpServerToolType]
public sealed class GroundedIntentMcpTools(
    ITenantContext tenant,
    TemporalWorkflowStarter temporal,
    IHttpContextAccessor httpContextAccessor,
    IAuthorizationService authorization)
{
    [McpServerTool(Name = "submit_business_intent")]
    [Description("Submit a business request for deterministic grounding. Tenant and caller identity come from the authenticated Keycloak token. Returns actual tenant-scoped CRM customer candidates when clarification is required.")]
    public async Task<GroundedIntentSubmission> SubmitBusinessIntent(
        [Description("The business request in natural language. Maximum 4,000 characters.")] string text,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(text))
            throw new ArgumentException("Business intent text is required.");
        if (text.Length > 4000)
            throw new ArgumentException("Business intent text must not exceed 4,000 characters.");

        var tenantId = tenant.TenantId;
        var subject = tenant.UserId;
        var correlationId = httpContextAccessor.HttpContext?.TraceIdentifier;
        if (string.IsNullOrWhiteSpace(correlationId))
            throw new InvalidOperationException("The authenticated request has no correlation identifier.");

        var workflowRef = await temporal.StartGroundedIntentAsync(
            text, tenantId, correlationId, subject, cancellationToken);
        var status = await temporal.WaitForGroundedIntentStatusAsync(workflowRef, cancellationToken);
        return new GroundedIntentSubmission(status.Status, workflowRef, correlationId, status.Question,
            status.Candidates, status.Trace, status.Data);
    }

    [McpServerTool(Name = "resolve_business_intent")]
    [Description("Resolve a pending CRM customer ambiguity in the original Temporal workflow. Supply the workflowRef returned by submit_business_intent, a customerId from its candidate list, and a unique requestId. Tenant and caller identity are taken from Keycloak, never from tool arguments.")]
    public async Task<GroundedIntentResolutionResponse> ResolveBusinessIntent(
        [Description("The workflowRef returned by submit_business_intent.")] string workflowRef,
        [Description("The customerId of one candidate returned by the original workflow.")] int customerId,
        [Description("A stable unique identifier for this selection request; reuse it for safe retries.")] string requestId,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(workflowRef) || workflowRef.Length > 512)
            throw new ArgumentException("A valid workflowRef is required.");
        if (string.IsNullOrWhiteSpace(requestId) || requestId.Length > 128)
            throw new ArgumentException("A non-empty requestId (maximum 128 characters) is required.");

        var http = httpContextAccessor.HttpContext
            ?? throw new UnauthorizedAccessException("An authenticated HTTP context is required.");
        var authorized = await authorization.AuthorizeAsync(http.User, null, CrmRoles.WritePolicy);
        if (!authorized.Succeeded)
            throw new UnauthorizedAccessException("The caller is not authorized to resolve business intent.");

        // These values are read only from the validated Keycloak principal.
        var tenantId = tenant.TenantId;
        var callerId = tenant.UserId;
        var expectedPrefix = $"GroundedIntent:{tenantId}:";
        if (!workflowRef.StartsWith(expectedPrefix, StringComparison.Ordinal))
            throw new UnauthorizedAccessException("The workflow does not belong to the authenticated tenant.");

        var status = await temporal.GetGroundedIntentStatusAsync(workflowRef, cancellationToken);
        if (!string.Equals(status.WorkflowRef, workflowRef, StringComparison.Ordinal) ||
            !string.Equals(status.TenantId, tenantId, StringComparison.Ordinal))
            throw new UnauthorizedAccessException("The workflow does not belong to the authenticated tenant.");
        if (!string.Equals(status.Initiator, callerId, StringComparison.Ordinal))
            throw new UnauthorizedAccessException("The caller is not authorized to resolve this workflow.");

        // A repeated requestId with the same candidate is an idempotent retry, including after signal delivery.
        if (status.LastResolution is { } previous &&
            string.Equals(previous.RequestId, requestId, StringComparison.Ordinal))
        {
            if (previous.CustomerId == customerId)
            {
                var replayed = previous.Status == "ACCEPTED"
                    ? await temporal.WaitForGroundedIntentCompletionAsync(workflowRef, cancellationToken)
                    : status;
                return ResolutionResponse(workflowRef, previous, replayed);
            }
            throw new ArgumentException("The requestId was already used for a different candidate.");
        }

        if (!string.Equals(status.Status, "NEEDS_CLARIFICATION", StringComparison.Ordinal))
            throw new InvalidOperationException($"Workflow is not awaiting clarification (status: {status.Status}).");
        if (!status.Candidates.Any(candidate => candidate.CustomerId == customerId))
            throw new ArgumentException("The selected customer is not in the original candidate set.");

        var selection = new GroundedIntentSelection(requestId, workflowRef, tenantId, callerId, customerId);
        await temporal.ResolveGroundedIntentAsync(workflowRef, selection, cancellationToken);
        var acknowledged = await temporal.WaitForGroundedIntentResolutionAsync(workflowRef, requestId, cancellationToken);
        var resolution = acknowledged.LastResolution;
        if (resolution is null || !string.Equals(resolution.RequestId, requestId, StringComparison.Ordinal))
            throw new InvalidOperationException("The workflow has not acknowledged the clarification signal yet.");
        var current = resolution.Status == "ACCEPTED"
            ? await temporal.WaitForGroundedIntentCompletionAsync(workflowRef, cancellationToken)
            : acknowledged;
        return ResolutionResponse(workflowRef, resolution, current);
    }

    private static GroundedIntentResolutionResponse ResolutionResponse(
        string workflowRef, GroundedIntentResolution resolution, GroundedIntentWorkflowStatus status) =>
        new(status.Status, workflowRef, resolution, status.Question, status.Candidates, status.Trace, status.Data);
}
