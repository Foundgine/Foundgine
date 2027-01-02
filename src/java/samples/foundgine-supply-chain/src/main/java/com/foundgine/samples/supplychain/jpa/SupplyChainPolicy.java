package com.foundgine.samples.supplychain.jpa;

import com.foundgine.runtime.authorization.FoundgineAuthorization;
import com.foundgine.core.abstractions.AuthorizationOperation;
import com.foundgine.core.abstractions.AuthorizationPredicate;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.runtime.authorization.AuthorizationIdentity;
import com.foundgine.runtime.authorization.FoundgineAuthorizationModel;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.samples.supplychain.Authorization;
import com.foundgine.samples.supplychain.model.SupplyChainFoundgineModel;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Runtime adapter for the starter's canonical fluent authorization declaration. */
public final class SupplyChainPolicy {
    private static final String TENANT_CLAIM = "tenant_id";
    private static final FoundgineAuthorizationModel FLUENT_MODEL =
            FoundgineAuthorization.buildAuthorization(new SupplyChainFoundgineModel());

    private SupplyChainPolicy() {}

    /**
     * Compiles the model declaration and binds it to the trusted caller. The caller's warehouse set
     * is an additional allow-list: an empty set denies warehouse rows; tenant predicates remain those
     * declared in the fluent model. Read-only mode is a deny-only host restriction.
     */
    public static ISemanticAuthorizationPolicy create(MetadataRegistry metadata, Authorization.Context caller) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(caller, "caller");
        requireEntity(metadata, "Supplier");
        requireEntity(metadata, "Warehouse");
        requireEntity(metadata, "Product");
        ISemanticAuthorizationPolicy declared = FLUENT_MODEL.createPolicy(() -> identity(caller));
        return new CallerRestrictions(declared, caller.allowedWarehouses(), caller.readOnly());
    }

    /** Actor claim values are projected from the trusted, server-created caller context only. */
    public static ExecutionContext executionContext(Authorization.Context caller) {
        Objects.requireNonNull(caller, "caller");
        return FLUENT_MODEL.createExecutionContext(identity(caller));
    }

    private static AuthorizationIdentity identity(Authorization.Context caller) {
        return new AuthorizationIdentity(true, Set.of(caller.role().name()), Map.of(TENANT_CLAIM, caller.tenantId()));
    }

    private static void requireEntity(MetadataRegistry metadata, String name) {
        for (var entity : metadata.entities()) if (entity.name().equals(name)) return;
        throw new IllegalStateException("Entity '" + name + "' is not in the starter metadata.");
    }

    private static final class CallerRestrictions implements ISemanticAuthorizationPolicy {
        private final ISemanticAuthorizationPolicy inner;
        private final Set<Integer> warehouses;
        private final boolean readOnly;

        private CallerRestrictions(ISemanticAuthorizationPolicy inner, Set<Integer> warehouses, boolean readOnly) {
            this.inner = inner;
            this.warehouses = Set.copyOf(warehouses);
            this.readOnly = readOnly;
        }

        @Override public boolean canAccessEntity(com.foundgine.core.abstractions.EntityId id) {
            return inner.canAccessEntity(id);
        }
        @Override public boolean canAccessField(com.foundgine.core.abstractions.EntityId entity,
                com.foundgine.core.abstractions.FieldId field) {
            return inner.canAccessField(entity, field);
        }
        @Override public boolean canAccessRelationship(com.foundgine.core.abstractions.EntityId entity,
                com.foundgine.core.abstractions.RelationshipId relationship) {
            return inner.canAccessRelationship(entity, relationship);
        }
        @Override public boolean canWriteEntity(com.foundgine.core.abstractions.EntityId id) {
            return !readOnly && inner.canWriteEntity(id);
        }
        @Override public boolean canMutateEntity(com.foundgine.core.abstractions.EntityId id,
                com.foundgine.core.semantic.planning.mutation.MutationKind kind) {
            return !readOnly && inner.canMutateEntity(id, kind);
        }
        @Override public boolean canWriteField(com.foundgine.core.abstractions.EntityId entity,
                com.foundgine.core.abstractions.FieldId field) {
            return !readOnly && inner.canWriteField(entity, field);
        }
        @Override public boolean canWriteRelationship(com.foundgine.core.abstractions.EntityId entity,
                com.foundgine.core.abstractions.RelationshipId relationship) {
            return !readOnly && inner.canWriteRelationship(entity, relationship);
        }

        @Override
        public AuthorizationPredicate getPredicate(
                com.foundgine.core.abstractions.EntityId id, AuthorizationOperation operation) {
            AuthorizationOperation scopedOperation = operation == AuthorizationOperation.WRITE
                    ? AuthorizationOperation.READ : operation;
            AuthorizationPredicate base = inner.getPredicate(id, scopedOperation);
            if ((operation != AuthorizationOperation.READ && operation != AuthorizationOperation.WRITE) ||
                    !id.equals(com.foundgine.core.abstractions.EntityId.create("Warehouse"))) return base;
            if (warehouses.isEmpty()) {
                AuthorizationPredicate deny = AuthorizationPredicate.constant("false");
                return base == null ? deny : AuthorizationPredicate.and(base, deny);
            }
            AuthorizationPredicate scope = null;
            for (Integer warehouse : warehouses) {
                AuthorizationPredicate equals = AuthorizationPredicate.equal(
                        AuthorizationPredicate.member(AuthorizationPredicate.resourceParameter("resource"), "Id"),
                        AuthorizationPredicate.constant(warehouse.toString()));
                scope = scope == null ? equals : AuthorizationPredicate.or(scope, equals);
            }
            return base == null ? scope : AuthorizationPredicate.and(base, scope);
        }

        @Override public com.foundgine.core.abstractions.AuthorizationDecision getEntityAccess(
                com.foundgine.core.abstractions.EntityId id, AuthorizationOperation operation,
                com.foundgine.core.abstractions.AuthorizationOperationName name) {
            if (operation == AuthorizationOperation.WRITE && readOnly)
                return com.foundgine.core.abstractions.AuthorizationDecision.DENIED;
            return inner.getEntityAccess(id, operation, name);
        }
    }
}
