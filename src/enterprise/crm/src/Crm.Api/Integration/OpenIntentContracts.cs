using System.Text.Json;
using System.Text.Json.Serialization;

namespace Crm.Api.Integration;

/// <summary>
/// CRM side of the open-intent stitch (contracts/schemas/open-intent-fragment.v1.json). The orchestration workflow sends a
/// semantic read fragment with its bindings already substituted; the CRM resolves and scopes it itself.
/// Non-retryable failure types: "IntentRejected" (outside the accepted grammar, entity or fields).
/// </summary>
public static class OpenIntentNames
{
    public const string ReadActivity = "foundgine.intent.read";
    public const string IntentRejected = "IntentRejected";
}

public sealed record OpenIntentFragmentRequest(
    [property: JsonPropertyName("schemaVersion")] int SchemaVersion,
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("correlationId")] string? CorrelationId,
    [property: JsonPropertyName("fragmentId")] string FragmentId,
    [property: JsonPropertyName("intent")] Dictionary<string, JsonElement> Intent);

/// <summary>data = { "count": n, "rows": [ { "Field": value } ] }; values are JSON scalars.</summary>
public sealed record CustomerCandidateRequest(
    [property: JsonPropertyName("tenantId")] string TenantId,
    [property: JsonPropertyName("customerName")] string CustomerName);

public sealed record CustomerCandidate(
    [property: JsonPropertyName("customerId")] int CustomerId,
    [property: JsonPropertyName("name")] string Name,
    [property: JsonPropertyName("email")] string Email);

public sealed record OpenIntentFragmentResult(
    [property: JsonPropertyName("data")] Dictionary<string, object?> Data);
