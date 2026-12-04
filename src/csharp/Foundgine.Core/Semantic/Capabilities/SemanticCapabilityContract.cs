using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Security;

namespace Foundgine.Core.Semantic.Capabilities;

/// <summary>
/// Canonical, machine-readable description of the semantic application surface.
/// The contract is descriptive and never replaces execution-time authorization.
/// </summary>
public sealed record SemanticCapabilityContract(
    int Version,
    IReadOnlyList<SemanticCapability> Capabilities);

/// <summary>
/// A named capability exposed by the semantic model.
/// </summary>
public sealed record SemanticCapability(
    string Id,
    string Name,
    EntityId TargetEntityId,
    AuthorizationDecision Access,
    IReadOnlyList<SemanticCapabilityInput> Inputs,
    IReadOnlyList<SemanticCapabilityConstraint> Constraints,
    IReadOnlyList<SemanticCapabilityEffect> Effects,
    IReadOnlyList<string> Fields,
    IReadOnlyList<string> Relationships)
{
    /// <summary>Canonical semantic action represented by this capability.</summary>
    public string Operation { get; init; } = "read";

    /// <summary>Whether executing the action may mutate application state.</summary>
    public bool HasSideEffects { get; init; }

    /// <summary>Whether repeated execution is semantically safe without an idempotency key.</summary>
    public bool IsIdempotent { get; init; }

    /// <summary>Semantic compatibility version of this capability definition.</summary>
    public int Version { get; init; } = SemanticVersionSet.CurrentCapabilityVersion;

    /// <summary>Security guarantees that planners/providers must preserve.</summary>
    public IReadOnlyList<string> RequiredSecurityInvariants { get; init; } = [];

    /// <summary>Returns the canonical invariant set when callers did not explicitly supply one.</summary>
    public IReadOnlyList<string> EffectiveSecurityInvariants => RequiredSecurityInvariants.Count > 0
        ? RequiredSecurityInvariants
        : SemanticCapabilitySecurityDefaults.For(this);
}

/// <summary>
/// Describes one input accepted by a semantic capability.
/// </summary>
public sealed record SemanticCapabilityInput(
    string Name,
    string Type,
    bool Required,
    string? Description = null);

/// <summary>
/// Describes a semantic precondition or execution constraint.
/// </summary>
public sealed record SemanticCapabilityConstraint(
    string Name,
    string Description);

/// <summary>
/// Describes a side effect that may result from executing a capability.
/// </summary>
public sealed record SemanticCapabilityEffect(
    string Name,
    string Description);
