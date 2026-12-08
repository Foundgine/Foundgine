using System.Text.Json;

namespace Foundgine.Runtime.Authorization.Generation;

/// <summary>Strict reader for the versioned, generator-emitted authorization declaration JSON.</summary>
public static class AuthorizationDeclarationIrJson
{
    public static AuthorizationDeclarationIr Deserialize(string json)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(json);
        using var document = JsonDocument.Parse(json);
        var root = document.RootElement;
        var claims = root.GetProperty("claims").EnumerateArray().Select(x => new AuthorizationClaimIr(
            x.GetProperty("member").GetString()!, x.GetProperty("claimName").GetString()!, Scalar(x.GetProperty("scalarType").GetString()))).ToArray();
        var entities = root.GetProperty("entities").EnumerateArray().Select(x => new AuthorizationEntityIr(
            x.GetProperty("semanticId").GetString()!, x.GetProperty("sourceType").GetString()!)).ToArray();
        var roles = root.GetProperty("roles").EnumerateArray().Select(role => new AuthorizationRoleIr(
            role.GetProperty("name").GetString()!, role.GetProperty("grants").EnumerateArray().Select(grant => new AuthorizationGrantIr(
                grant.GetProperty("entityId").GetString()!,
                grant.GetProperty("operations").EnumerateArray().Select(x => Operation(x.GetString())).ToArray(),
                Scope(grant.GetProperty("scope").GetString()),
                grant.TryGetProperty("predicate", out var predicate) ? Predicate(predicate) : null,
                Members(grant, "fields"), Members(grant, "relationships"),
                grant.GetProperty("capabilities").EnumerateArray().Select(x => x.GetString()!).ToArray(),
                FieldSelection(grant), CapabilityConditions(grant))).ToArray())).ToArray();
        var overlays = root.GetProperty("overlays").EnumerateArray().Select(x => new AuthorizationOverlayIr(
            Enum.Parse<AuthorizationOverlayOperation>(x.GetProperty("operation").GetString()!, true),
            x.GetProperty("target").GetString()!, x.GetProperty("source").GetString()!)).ToArray();
        return new AuthorizationDeclarationIr(root.GetProperty("schemaVersion").GetInt32(),
            root.GetProperty("actorType").GetString()!, claims, entities, roles, overlays).Normalize();
    }

    private static AuthorizationCapabilityConditionIr[]? CapabilityConditions(JsonElement grant) =>
        grant.TryGetProperty("capabilityConditions", out var values)
            ? values.EnumerateArray().Select(x => new AuthorizationCapabilityConditionIr(
                x.GetProperty("capability").GetString()!,
                x.TryGetProperty("predicate", out var predicate) ? Predicate(predicate) : null,
                x.TryGetProperty("maxAgeSeconds", out var age) ? age.GetInt64() : null,
                x.TryGetProperty("authTimeClaim", out var claim) ? claim.GetString() : null,
                x.TryGetProperty("evidence", out var evidence)
                    ? evidence.EnumerateArray().Select(e => new AuthorizationEvidenceIr(
                        e.GetProperty("claim").GetString()!, e.TryGetProperty("value", out var v) ? v.GetString() : null,
                        e.TryGetProperty("pattern", out var pattern) ? pattern.GetString() : null,
                        e.TryGetProperty("minLength", out var min) ? min.GetInt32() : null,
                        e.TryGetProperty("maxLength", out var max) ? max.GetInt32() : null)).ToArray()
                    : [])).ToArray()
            : null;

    private static AuthorizationFieldSelectionIr? FieldSelection(JsonElement grant) =>
        grant.TryGetProperty("fieldSelection", out var selection)
            ? new AuthorizationFieldSelectionIr(
                selection.GetProperty("mode").GetString() switch
                {
                    "includeAll" => AuthorizationFieldMode.IncludeAll,
                    "excludeAll" => AuthorizationFieldMode.ExcludeAll,
                    var mode => throw new JsonException($"Unsupported authorization field mode '{mode}'.")
                },
                selection.GetProperty("except").EnumerateArray().Select(x => x.GetString()!).ToArray())
            : null;

    private static AuthorizationMemberGrantIr[] Members(JsonElement grant, string property) =>
        grant.TryGetProperty(property, out var values) ? values.EnumerateArray().Select(x => new AuthorizationMemberGrantIr(
            x.GetProperty("member").GetString()!, x.GetProperty("operations").EnumerateArray().Select(v => Operation(v.GetString())).ToArray())).ToArray() : [];

    private static AuthorizationPredicateIr Predicate(JsonElement node)
    {
        var kind = node.GetProperty("kind").GetString();
        return kind switch
        {
            "constant" => new AuthorizationPredicateIr.Constant(node.GetProperty("value").ValueKind switch
            {
                JsonValueKind.True => true, JsonValueKind.False => false,
                _ => throw new JsonException("Authorization predicate constants must be booleans.")
            }),
            "actor" => new AuthorizationPredicateIr.Actor(node.GetProperty("name").GetString()!),
            "resource" => new AuthorizationPredicateIr.Resource(node.GetProperty("name").GetString()!),
            "equal" => new AuthorizationPredicateIr.Equal(Predicate(node.GetProperty("left")), Predicate(node.GetProperty("right"))),
            "notEqual" or "not-equal" => new AuthorizationPredicateIr.NotEqual(Predicate(node.GetProperty("left")), Predicate(node.GetProperty("right"))),
            "and" => new AuthorizationPredicateIr.And(Predicate(node.GetProperty("left")), Predicate(node.GetProperty("right"))),
            "or" => new AuthorizationPredicateIr.Or(Predicate(node.GetProperty("left")), Predicate(node.GetProperty("right"))),
            "not" => new AuthorizationPredicateIr.Not(Predicate(node.GetProperty("operand"))),
            _ => throw new JsonException($"Unsupported authorization predicate kind '{kind}'.")
        };
    }

    private static AuthorizationScalarType Scalar(string? value) => value?.ToLowerInvariant() switch
    {
        "string" => AuthorizationScalarType.String, "int32" => AuthorizationScalarType.Int32,
        "int64" => AuthorizationScalarType.Int64, "uuid" => AuthorizationScalarType.Uuid,
        _ => throw new JsonException($"Unsupported authorization scalar type '{value}'.")
    };
    private static AuthorizationOperationIr Operation(string? value) => value?.ToLowerInvariant() switch
    {
        "read" => AuthorizationOperationIr.Read, "create" => AuthorizationOperationIr.Create,
        "update" => AuthorizationOperationIr.Update, "delete" => AuthorizationOperationIr.Delete,
        _ => throw new JsonException($"Unsupported authorization operation '{value}'.")
    };
    private static AuthorizationGrantScope Scope(string? value) => value?.ToLowerInvariant() switch
    {
        "none" => AuthorizationGrantScope.None, "root" => AuthorizationGrantScope.Root,
        "nested" => AuthorizationGrantScope.Nested,
        _ => throw new JsonException($"Unsupported authorization grant scope '{value}'.")
    };
}
