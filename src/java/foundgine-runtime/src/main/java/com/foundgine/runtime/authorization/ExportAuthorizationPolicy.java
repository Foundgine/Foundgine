package com.foundgine.runtime.authorization;

import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.SemanticModel;
import com.foundgine.core.semantic.authorization.IExplicitNamedOperationPolicy;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;

/**
 * Read policy used for export planning. Every entity the plan touches also needs the explicit
 * "&lt;Entity&gt;.Export" capability, and that capability's row predicate narrows the exported rows.
 */
public final class ExportAuthorizationPolicy implements ISemanticAuthorizationPolicy {
    private final IExplicitNamedOperationPolicy inner;
    private final SemanticModel model;

    public ExportAuthorizationPolicy(IExplicitNamedOperationPolicy inner, SemanticModel model) {
        this.inner = java.util.Objects.requireNonNull(inner, "inner");
        this.model = java.util.Objects.requireNonNull(model, "model");
    }

    private AuthorizationDecision capability(EntityId id) {
        String[] name = new String[1];
        if (!model.tryGet(id, entity -> name[0] = entity.name())) return AuthorizationDecision.DENIED;
        return inner.getEntityAccess(
                id, AuthorizationOperation.READ, new AuthorizationOperationName(name[0] + ".Export"));
    }

    @Override public boolean canAccessEntity(EntityId id) {
        return inner.getEntityAccess(id, AuthorizationOperation.READ).isAllowed() && capability(id).isAllowed();
    }

    @Override public boolean canAccessField(EntityId entityId, FieldId fieldId) {
        return inner.canAccessField(entityId, fieldId);
    }

    @Override public boolean canAccessRelationship(EntityId sourceEntityId, RelationshipId relationshipId) {
        return inner.canAccessRelationship(sourceEntityId, relationshipId);
    }

    @Override public AuthorizationDecision getEntityAccess(EntityId id, AuthorizationOperation operation) {
        return operation == AuthorizationOperation.READ && canAccessEntity(id)
                ? AuthorizationDecision.ALLOWED
                : AuthorizationDecision.DENIED;
    }

    @Override public AuthorizationDecision getEntityAccess(
            EntityId id, AuthorizationOperation operation, AuthorizationOperationName name) {
        return getEntityAccess(id, operation);
    }

    @Override public AuthorizationDecision getFieldAccess(
            EntityId id, FieldId field, AuthorizationOperation operation) {
        return inner.getFieldAccess(id, field, operation);
    }

    @Override public AuthorizationDecision getRelationshipAccess(
            EntityId id, RelationshipId relationship, AuthorizationOperation operation) {
        return inner.getRelationshipAccess(id, relationship, operation);
    }

    @Override public AuthorizationPredicate getPredicate(EntityId id, AuthorizationOperation operation) {
        var read = inner.getPredicate(id, operation);
        // Both are kept: the export capability may only narrow what ordinary read access allows.
        var entity = inner.getEntityAccess(id, operation).predicate();
        var export = capability(id).predicate();
        return and(and(read, entity), export);
    }

    private static AuthorizationPredicate and(AuthorizationPredicate left, AuthorizationPredicate right) {
        if (left == null) return right;
        if (right == null || right.equals(left)) return left;
        return AuthorizationPredicate.and(left, right);
    }
}
