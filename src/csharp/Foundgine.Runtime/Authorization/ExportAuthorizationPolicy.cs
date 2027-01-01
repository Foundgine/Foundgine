using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;

namespace Foundgine.Runtime.Authorization;

/// <summary>
/// Read policy used for export planning. Every entity the plan touches also needs the explicit
/// "&lt;Entity&gt;.Export" capability, and that capability's row predicate narrows the exported rows.
/// </summary>
internal sealed class ExportAuthorizationPolicy(IExplicitNamedOperationPolicy inner, SemanticModel model)
    : ISemanticAuthorizationPolicy
{
    private AuthorizationDecision Capability(EntityId id) =>
        model.TryGet(id, out var entity)
            ? inner.GetEntityAccess(id, AuthorizationOperation.Read,
                new AuthorizationOperationName(entity.Name + ".Export"))
            : AuthorizationDecision.Denied;

    public bool CanAccessEntity(EntityId entityId) =>
        inner.GetEntityAccess(entityId, AuthorizationOperation.Read).IsAllowed && Capability(entityId).IsAllowed;

    public bool CanAccessField(EntityId entityId, FieldId fieldId) => inner.CanAccessField(entityId, fieldId);

    public bool CanAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) =>
        inner.CanAccessRelationship(sourceEntityId, relationshipId);

    public AuthorizationDecision GetEntityAccess(EntityId entityId, AuthorizationOperation operation) =>
        operation == AuthorizationOperation.Read && CanAccessEntity(entityId)
            ? AuthorizationDecision.Allowed
            : AuthorizationDecision.Denied;

    public AuthorizationDecision GetEntityAccess(EntityId entityId, AuthorizationOperation operation,
        AuthorizationOperationName? name) => GetEntityAccess(entityId, operation);

    public AuthorizationDecision GetFieldAccess(EntityId entityId, FieldId fieldId, AuthorizationOperation operation) =>
        inner.GetFieldAccess(entityId, fieldId, operation);

    public AuthorizationDecision GetRelationshipAccess(EntityId sourceEntityId, RelationshipId relationshipId,
        AuthorizationOperation operation) =>
        inner.GetRelationshipAccess(sourceEntityId, relationshipId, operation);

    public AuthorizationPredicate? GetPredicate(EntityId entityId, AuthorizationOperation operation)
    {
        var read = inner.GetPredicate(entityId, operation);
        // Both are kept: the export capability may only narrow what ordinary read access allows.
        var entity = inner.GetEntityAccess(entityId, operation).Predicate;
        var export = Capability(entityId).Predicate;
        return And(And(read, entity), export);
    }

    private static AuthorizationPredicate? And(AuthorizationPredicate? left, AuthorizationPredicate? right) =>
        left is null ? right
        : right is null || right == left ? left
        : AuthorizationPredicate.And(left, right);
}
