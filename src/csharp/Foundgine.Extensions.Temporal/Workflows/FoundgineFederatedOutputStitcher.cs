using System.Text.Json;
using System.Text.Json.Serialization;
using Foundgine.Extensions.Temporal.Contracts;

namespace Foundgine.Extensions.Temporal.Workflows;

/// <summary>
/// Validated activity result envelope for one domain capability. Rows are keyed by the domain's
/// YAML-declared identity anchor, not by an inferred property name.
/// </summary>
public sealed record FoundgineFederatedCapabilityOutput(
    [property: JsonPropertyName("domain")] string Domain,
    [property: JsonPropertyName("capability")] string Capability,
    [property: JsonPropertyName("metadataFingerprint")] string MetadataFingerprint,
    [property: JsonPropertyName("identityProperty")] string IdentityProperty,
    [property: JsonPropertyName("rows")] IReadOnlyList<JsonElement> Rows);

/// <summary>Deterministic, I/O-free identity join and output projection for a compiled federated workflow.</summary>
public static class FoundgineFederatedOutputStitcher
{
    public static string Stitch(FoundgineProcessDefinition definition, IReadOnlyDictionary<string, string?> stepOutputs)
    {
        ArgumentNullException.ThrowIfNull(definition);
        ArgumentNullException.ThrowIfNull(stepOutputs);
        var workflow = definition.Federation
            ?? throw new ArgumentException("The process has no compiled federation workflow context.", nameof(definition));
        var anchors = workflow.IdentityAnchors?.ToDictionary(x => x.Domain, StringComparer.OrdinalIgnoreCase)
            ?? throw new InvalidOperationException("The federation workflow has no compiled identity anchors.");
        if (anchors.Count != workflow.Domains.Count || anchors.Count < 2 || !anchors.ContainsKey(workflow.SubjectDomain) ||
            workflow.Domains.Any(domain => !anchors.ContainsKey(domain)))
            throw new InvalidOperationException("The federation identity anchors are incomplete.");

        var results = new List<CapabilityRows>();
        foreach (var step in definition.Steps)
        {
            if (step.Grounding is null)
                throw new InvalidOperationException($"Federated step '{step.Name}' has no grounded domain provenance.");
            if (!stepOutputs.TryGetValue(step.Name, out var json) || string.IsNullOrWhiteSpace(json))
                throw new InvalidOperationException($"Federated step '{step.Name}' returned no result envelope.");
            if (!anchors.TryGetValue(step.Grounding.Domain, out var anchor))
                throw new InvalidOperationException($"Domain '{step.Grounding.Domain}' has no declared anchor for identity '{workflow.SubjectIdentity}'.");

            using var document = JsonDocument.Parse(json);
            JsonElement[] envelopes = document.RootElement.ValueKind == JsonValueKind.Array
                ? document.RootElement.EnumerateArray().Select(x => x).ToArray()
                : new[] { document.RootElement }; // Backward-compatible single-capability result.
            if (envelopes.Length == 0)
                throw new InvalidOperationException($"Federated step '{step.Name}' returned no capability envelopes.");

            var declaredCapabilities = step.Grounding.Capabilities.Count == 0
                ? null
                : step.Grounding.Capabilities.ToHashSet(StringComparer.OrdinalIgnoreCase);
            foreach (var root in envelopes)
            {
                if (root.ValueKind != JsonValueKind.Object)
                    throw new InvalidOperationException($"Federated step '{step.Name}' result must contain capability objects.");
                var domain = RequiredString(root, "domain", step.Name);
                var capability = RequiredString(root, "capability", step.Name);
                var fingerprint = RequiredString(root, "metadataFingerprint", step.Name);
                var identityProperty = RequiredString(root, "identityProperty", step.Name);
                if (!string.Equals(domain, step.Grounding.Domain, StringComparison.OrdinalIgnoreCase) ||
                    (declaredCapabilities is null
                        ? !string.Equals(capability, step.Grounding.Capability, StringComparison.Ordinal)
                        : !declaredCapabilities.Contains(domain + "." + capability)))
                    throw new InvalidOperationException($"Federated step '{step.Name}' returned a capability outside its grounded subworkflow.");
                if (!string.Equals(fingerprint, step.Grounding.MetadataFingerprint, StringComparison.OrdinalIgnoreCase))
                    throw new InvalidOperationException($"Federated step '{step.Name}' returned a stale metadata fingerprint.");
                if (!string.Equals(identityProperty, anchor.Property, StringComparison.Ordinal))
                    throw new InvalidOperationException($"Federated step '{step.Name}' used identity property '{identityProperty}', expected YAML anchor '{anchor.Property}'.");
                if (!root.TryGetProperty("rows", out var rows) || rows.ValueKind != JsonValueKind.Array)
                    throw new InvalidOperationException($"Federated step '{step.Name}' result must contain a rows array.");

                var indexed = new Dictionary<string, JsonElement>(StringComparer.Ordinal);
                foreach (var row in rows.EnumerateArray())
                {
                    if (row.ValueKind != JsonValueKind.Object || !row.TryGetProperty(anchor.Property, out var identity))
                        throw new InvalidOperationException($"Federated step '{step.Name}' has a row without identity anchor '{anchor.Property}'.");
                    var key = ScalarKey(identity, step.Name, anchor.Property);
                    if (!indexed.TryAdd(key, row.Clone()))
                        throw new InvalidOperationException($"Federated step '{step.Name}' returned duplicate identity '{key}'.");
                }
                results.Add(new(step, domain, capability, indexed));
            }
        }

        var identities = workflow.Combine switch
        {
            "intersect" => results.Select(x => x.Rows.Keys.ToHashSet(StringComparer.Ordinal))
                .Aggregate((left, right) => { left.IntersectWith(right); return left; }),
            "union" or "merge" => results.SelectMany(x => x.Rows.Keys).ToHashSet(StringComparer.Ordinal),
            _ => throw new InvalidOperationException($"Unsupported federation combine mode '{workflow.Combine}'.")
        };

        var projected = new List<Dictionary<string, object?>>(identities.Count);
        foreach (var identity in identities.Order(StringComparer.Ordinal))
        {
            var output = new Dictionary<string, object?>(StringComparer.Ordinal);
            foreach (var field in workflow.OutputFields)
            {
                if (field.From == "identity") { output[field.Name] = identity; continue; }
                var parts = field.From.Split('.', 3);
                if (parts.Length != 3)
                    throw new InvalidOperationException($"Federated output field '{field.Name}' has invalid source '{field.From}'.");
                var matches = results.Where(x =>
                    string.Equals(x.Domain, parts[0], StringComparison.OrdinalIgnoreCase) &&
                    string.Equals(x.Capability, parts[1], StringComparison.Ordinal)).ToArray();
                if (matches.Length > 1)
                    throw new InvalidOperationException($"Federated output field '{field.Name}' resolves to multiple executed capabilities.");
                if (matches.Length == 1 && matches[0].Rows.TryGetValue(identity, out var row) && row.TryGetProperty(parts[2], out var value))
                    output[field.Name] = ToObject(value);
                else output[field.Name] = null;
            }
            projected.Add(output);
        }
        return JsonSerializer.Serialize(projected);
    }

    private static string RequiredString(JsonElement element, string property, string step)
    {
        if (!element.TryGetProperty(property, out var value) || value.ValueKind != JsonValueKind.String ||
            string.IsNullOrWhiteSpace(value.GetString()))
            throw new InvalidOperationException($"Federated step '{step}' result is missing '{property}'.");
        return value.GetString()!;
    }

    private static string ScalarKey(JsonElement value, string step, string property) => value.ValueKind switch
    {
        JsonValueKind.String => value.GetString()!,
        JsonValueKind.Number => value.GetRawText(),
        _ => throw new InvalidOperationException($"Federated step '{step}' identity '{property}' must be a string or number.")
    };

    private static object? ToObject(JsonElement value) => value.ValueKind switch
    {
        JsonValueKind.String => value.GetString(),
        JsonValueKind.Number when value.TryGetInt64(out var integer) => integer,
        JsonValueKind.Number => value.GetDecimal(),
        JsonValueKind.True => true,
        JsonValueKind.False => false,
        JsonValueKind.Null => null,
        JsonValueKind.Array or JsonValueKind.Object => value.Clone(),
        _ => value.GetRawText()
    };

    private sealed record CapabilityRows(FoundgineProcessStep Step, string Domain, string Capability,
        IReadOnlyDictionary<string, JsonElement> Rows);
}
