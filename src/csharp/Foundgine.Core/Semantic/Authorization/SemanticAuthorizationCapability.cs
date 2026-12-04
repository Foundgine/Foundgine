using Foundgine.Core.Abstractions;

namespace Foundgine.Core.Semantic.Authorization;

/// <summary>Read/write capability information for one semantic field.</summary>
public sealed record SemanticFieldAuthorizationCapability(
    FieldId FieldId,
    string Name,
    AuthorizationDecision Read,
    AuthorizationDecision Write);

/// <summary>Read/write capability information for one semantic relationship.</summary>
public sealed record SemanticRelationshipAuthorizationCapability(
    RelationshipId RelationshipId,
    string Name,
    EntityId TargetEntityId,
    AuthorizationDecision Read,
    AuthorizationDecision Write);

/// <summary>
/// Capability information for one entity. This is descriptive context for
/// callers such as APIs and AI agents; it is not an authorization bypass.
/// Execution still evaluates the policy independently.
/// </summary>
public sealed record SemanticAuthorizationCapability(
    EntityId EntityId,
    string Name,
    AuthorizationDecision Read,
    AuthorizationDecision Write,
    IReadOnlyList<SemanticFieldAuthorizationCapability> Fields,
    IReadOnlyList<SemanticRelationshipAuthorizationCapability> Relationships);

/// <summary>Complete semantic capability description for the current policy.</summary>
public sealed record SemanticAuthorizationCapabilities(
    IReadOnlyList<SemanticAuthorizationCapability> Entities);
