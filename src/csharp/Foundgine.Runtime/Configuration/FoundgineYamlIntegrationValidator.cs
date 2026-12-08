using System;
using System.Collections.Generic;
using System.Linq;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Cross-declaration checks over the complete selected integration. Every error is reported together.
/// Existence of relationship targets and join properties is already validated by the configuration compiler;
/// this stage adds the checks that only matter once relationships are stitched across sources.
/// </summary>
internal static class FoundgineYamlIntegrationValidator
{
    // Types with a well-defined equality that can be used to join rows from different sources.
    private static readonly HashSet<string> JoinTypes = new(StringComparer.Ordinal) { "string", "int32", "int64", "uuid" };

    public static void Validate(IReadOnlyList<IntegrationModelMetadata> models)
    {
        var errors = new List<string>();
        var byName = models.GroupBy(x => x.Name, StringComparer.Ordinal)
            .ToDictionary(x => x.Key, x => x.First(), StringComparer.Ordinal);
        foreach (var model in models)
        {
            var properties = model.Properties.ToDictionary(x => x.Name, x => x.Type, StringComparer.Ordinal);
            foreach (var relationship in model.Relationships)
            {
                if (relationship.SourceProperty is null || relationship.TargetProperty is null) continue;
                if (!byName.TryGetValue(relationship.Target, out var target)) continue;
                var targetProperties = target.Properties.ToDictionary(x => x.Name, x => x.Type, StringComparer.Ordinal);
                if (!properties.TryGetValue(relationship.SourceProperty, out var sourceType) ||
                    !targetProperties.TryGetValue(relationship.TargetProperty, out var targetType)) continue;
                var label = $"Relationship '{relationship.Name}' on '{model.Name}'";
                if (!JoinTypes.Contains(sourceType) || !JoinTypes.Contains(targetType))
                    errors.Add($"{label} joins '{sourceType}' to '{targetType}'; join keys must be string, int32, int64 or uuid.");
                else if (!string.Equals(sourceType, targetType, StringComparison.Ordinal))
                    errors.Add($"{label} joins incompatible key types '{sourceType}' and '{targetType}'; declare a conversion or align the types.");
            }
        }
        if (errors.Count > 0) throw new FoundgineYamlConfigurationException(errors.ToArray());
    }
}
