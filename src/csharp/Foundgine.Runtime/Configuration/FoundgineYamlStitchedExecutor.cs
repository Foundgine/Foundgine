using System;
using System.Collections.Generic;
using System.Collections.Frozen;
using System.Linq;
using System.Security;
using System.Threading;
using System.Threading.Tasks;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Runs a parent segment and a child segment through their own <see cref="IFoundgineExecutor"/> instances and stitches
/// the projected rows along one declared relationship. Each segment is a complete, independently authorized engine
/// execution: the child request must carry its own security context and warrant, and a warrant is never shared between
/// segments because the engine consumes it once. This class never reads data itself and never widens access.
/// </summary>
public sealed class FoundgineYamlStitchedExecutor
{
    private readonly IntegrationMetadata _integration;
    private readonly FoundgineYamlMappingProjector _projector;
    private readonly IFoundgineExecutor _parentExecutor;
    private readonly IFoundgineExecutor _childExecutor;
    private readonly int _maxJoinKeys;

    public const int DefaultMaxJoinKeys = 10_000;

    public FoundgineYamlStitchedExecutor(IntegrationMetadata integration, FoundgineYamlMappingProjector projector,
        IFoundgineExecutor parentExecutor, IFoundgineExecutor childExecutor, int maxJoinKeys = DefaultMaxJoinKeys)
    {
        _integration = integration ?? throw new ArgumentNullException(nameof(integration));
        _projector = projector ?? throw new ArgumentNullException(nameof(projector));
        _parentExecutor = parentExecutor ?? throw new ArgumentNullException(nameof(parentExecutor));
        _childExecutor = childExecutor ?? throw new ArgumentNullException(nameof(childExecutor));
        _maxJoinKeys = maxJoinKeys > 0 ? maxJoinKeys : throw new ArgumentOutOfRangeException(nameof(maxJoinKeys), "The join-key limit must be positive.");
    }

    /// <param name="parentRequest"></param>
    /// <param name="childRequestFactory">Builds the child segment request from the distinct, non-null parent join keys;
    /// it is not called when the parent returned no join keys.</param>
    /// <param name="parentModel"></param>
    /// <param name="parentVersion"></param>
    /// <param name="relationshipName"></param>
    /// <param name="context"></param>
    /// <param name="cancellationToken"></param>
    public async Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> ExecuteAsync(
        string parentModel, string parentVersion, string relationshipName, SemanticRequest parentRequest,
        Func<IReadOnlySet<object>, SemanticRequest> childRequestFactory, ExecutionContext? context = null,
        CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(parentRequest);
        ArgumentNullException.ThrowIfNull(childRequestFactory);

        var parent = Model(parentModel, parentVersion);
        var relationship = parent.Relationships.FirstOrDefault(x => x.Name == relationshipName)
            ?? throw new ArgumentException($"Model '{parentModel}' declares no relationship '{relationshipName}'.");
        var child = OnlyVersionOf(relationship.Target);

        if (parentRequest.Security is null)
            throw new SecurityException("The parent segment requires its own security context.");

        var parentResult = await _parentExecutor.ExecuteAsync(parentRequest, context, cancellationToken).ConfigureAwait(false);
        var parents = Project(parentResult, parent);

        var keys = new HashSet<object>();
        foreach (var row in parents)
        {
            if (!row.TryGetValue(relationship.SourceProperty!, out var key) || key is null || !keys.Add(key)) continue;
            if (keys.Count > _maxJoinKeys)
                throw new InvalidOperationException($"Relationship '{relationship.Name}' exceeded the configured join-key limit of {_maxJoinKeys}.");
        }
        if (keys.Count == 0)
            return FoundgineYamlRelationshipStitcher.Stitch(parents, Array.Empty<IReadOnlyDictionary<string, object?>>(), relationship);

        // Do not expose the mutable accumulator to host code. The immutable snapshot also makes the exact
        // authorization scope used to construct the child request stable for the duration of this operation.
        var childRequest = childRequestFactory(keys.ToFrozenSet()) ?? throw new InvalidOperationException("childRequestFactory returned null.");
        if (childRequest.Security is null)
            throw new SecurityException("The child segment requires its own security context.");
        var parentWarrant = parentRequest.Security.Warrant;
        var childWarrant = childRequest.Security.Warrant;
        if (string.Equals(childWarrant.Id, parentWarrant.Id, StringComparison.Ordinal) ||
            string.Equals(childWarrant.Digest, parentWarrant.Digest, StringComparison.Ordinal))
            throw new SecurityException("The child segment must have a distinct warrant identity.");

        var childResult = await _childExecutor.ExecuteAsync(childRequest, context, cancellationToken).ConfigureAwait(false);
        return FoundgineYamlRelationshipStitcher.Stitch(parents, Project(childResult, child), relationship);
    }

    private IReadOnlyList<IReadOnlyDictionary<string, object?>> Project(ExecutionResult? result, IntegrationModelMetadata model)
    {
        if (result is null) throw new InvalidOperationException("A segment returned no result.");
        return result.Rows.Select(row => _projector.ProjectResponse(model.Name, model.Version, row.Values)).ToList();
    }

    private IntegrationModelMetadata Model(string name, string version) =>
        _integration.Models.FirstOrDefault(x => x.Name == name && x.Version == version)
        ?? throw new ArgumentException($"Model '{name}' version '{version}' is not part of this integration.");

    /// <summary>A relationship names only a model, so an ambiguous target version fails closed instead of picking one.</summary>
    private IntegrationModelMetadata OnlyVersionOf(string name)
    {
        var matches = _integration.Models.Where(x => x.Name == name).ToList();
        if (matches.Count != 1)
            throw new InvalidOperationException($"Relationship target '{name}' must resolve to exactly one model version, found {matches.Count}.");
        return matches[0];
    }
}
