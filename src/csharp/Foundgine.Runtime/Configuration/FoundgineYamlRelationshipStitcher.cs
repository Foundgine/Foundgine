using System;
using System.Collections.Generic;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Joins already authorized, already projected rows from two sources along a declared relationship.
/// This stage never reads data and never widens access: it only combines the rows it is given, so row and field
/// visibility remain decided by the per-source engine executions that produced them.
/// </summary>
public static class FoundgineYamlRelationshipStitcher
{
    /// <summary>
    /// Returns copies of the parent rows with the matching child rows attached under the relationship name:
    /// a list for a many relationship, a single row or null for a one relationship. A null join key never matches.
    /// A one relationship that matches more than one child fails closed instead of choosing arbitrarily.
    /// </summary>
    public static IReadOnlyList<IReadOnlyDictionary<string, object?>> Stitch(
        IReadOnlyList<IReadOnlyDictionary<string, object?>> parents,
        IReadOnlyList<IReadOnlyDictionary<string, object?>> children,
        IntegrationRelationshipMetadata relationship)
    {
        ArgumentNullException.ThrowIfNull(parents);
        ArgumentNullException.ThrowIfNull(children);
        ArgumentNullException.ThrowIfNull(relationship);
        var sourceProperty = relationship.SourceProperty
            ?? throw new InvalidOperationException($"Relationship '{relationship.Name}' has no sourceProperty.");
        var targetProperty = relationship.TargetProperty
            ?? throw new InvalidOperationException($"Relationship '{relationship.Name}' has no targetProperty.");

        var index = new Dictionary<object, List<IReadOnlyDictionary<string, object?>>>();
        foreach (var child in children)
        {
            if (!child.TryGetValue(targetProperty, out var key) || key is null) continue;
            if (!index.TryGetValue(key, out var bucket)) index[key] = bucket = [];
            bucket.Add(child);
        }

        var result = new List<IReadOnlyDictionary<string, object?>>(parents.Count);
        foreach (var parent in parents)
        {
            var stitched = new Dictionary<string, object?>(parent, StringComparer.Ordinal);
            List<IReadOnlyDictionary<string, object?>>? matches = null;
            if (parent.TryGetValue(sourceProperty, out var key) && key is not null) index.TryGetValue(key, out matches);
            if (relationship.Many)
                stitched[relationship.Name] = (IReadOnlyList<IReadOnlyDictionary<string, object?>>)(matches is null
                    ? Array.Empty<IReadOnlyDictionary<string, object?>>()
                    : matches.ToArray());
            else if (matches is { Count: > 1 })
                throw new InvalidOperationException($"Relationship '{relationship.Name}' is declared as one but matched {matches.Count} rows.");
            else
                stitched[relationship.Name] = matches is { Count: 1 } ? matches[0] : null;
            result.Add(stitched);
        }
        return result;
    }
}
