using System.Text.Json.Serialization;

namespace Crm.Api.Integration;

/// <summary>Wire contract matching com.enterprise.orchestration.GroundedIntent.Request.</summary>
public sealed record GroundedIntentWorkflowRequest(
    [property: JsonPropertyName("text")] string Text,
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("correlationId")] string CorrelationId,
    [property: JsonPropertyName("initiator")] string Initiator);

public sealed record GroundedIntentCandidate(
    [property: JsonPropertyName("customerId")] int CustomerId,
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("email")] string Email);

public sealed record GroundingTrace(
    [property: JsonPropertyName("level")] string Level,
    [property: JsonPropertyName("input")] string Input,
    [property: JsonPropertyName("output")] string Output,
    [property: JsonPropertyName("explanation")] string Explanation);

public sealed record GroundedIntentWorkflowStatus(
    [property: JsonPropertyName("status")] string Status,
    [property: JsonPropertyName("question")] string? Question,
    [property: JsonPropertyName("candidates")] IReadOnlyList<GroundedIntentCandidate> Candidates,
    [property: JsonPropertyName("trace")] IReadOnlyList<GroundingTrace> Trace,
    [property: JsonPropertyName("data")] object? Data,
    [property: JsonPropertyName("workflowRef")] string WorkflowRef,
    [property: JsonPropertyName("tenantId")] string? TenantId,
    [property: JsonPropertyName("initiator")] string? Initiator,
    [property: JsonPropertyName("lastResolution")] GroundedIntentResolution? LastResolution);

public sealed record GroundedIntentSelection(
    [property: JsonPropertyName("requestId")] string RequestId,
    [property: JsonPropertyName("workflowRef")] string WorkflowRef,
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("callerId")] string CallerId,
    [property: JsonPropertyName("customerId")] int CustomerId);

public sealed record GroundedIntentResolution(
    [property: JsonPropertyName("requestId")] string RequestId,
    [property: JsonPropertyName("customerId")] int CustomerId,
    [property: JsonPropertyName("status")] string Status,
    [property: JsonPropertyName("message")] string Message);

public sealed record GroundedIntentSubmission(
    [property: JsonPropertyName("status")] string Status,
    [property: JsonPropertyName("workflowRef")] string WorkflowRef,
    [property: JsonPropertyName("correlationId")] string CorrelationId,
    [property: JsonPropertyName("question")] string? Question,
    [property: JsonPropertyName("candidates")] IReadOnlyList<GroundedIntentCandidate> Candidates,
    [property: JsonPropertyName("trace")] IReadOnlyList<GroundingTrace> Trace,
    [property: JsonPropertyName("data")] object? Data);

public sealed record GroundedIntentResolutionResponse(
    [property: JsonPropertyName("status")] string Status,
    [property: JsonPropertyName("workflowRef")] string WorkflowRef,
    [property: JsonPropertyName("resolution")] GroundedIntentResolution? Resolution,
    [property: JsonPropertyName("question")] string? Question,
    [property: JsonPropertyName("candidates")] IReadOnlyList<GroundedIntentCandidate> Candidates,
    [property: JsonPropertyName("trace")] IReadOnlyList<GroundingTrace> Trace,
    [property: JsonPropertyName("data")] object? Data);
