package com.foundgine.core.semantic.planning.mutation;

import com.foundgine.core.semantic.mutation.SemanticMutationKind;
import com.foundgine.core.semantic.query.MutationRowRules;
import com.foundgine.core.semantic.query.RelatedRowAuthorization;
import com.foundgine.core.abstractions.AuthorizationPredicate;
import java.util.TreeMap;
import com.foundgine.core.abstractions.*;
import com.foundgine.core.semantic.authorization.*;
import com.foundgine.core.semantic.mutation.SemanticMutationPlan;
import com.foundgine.core.semantic.query.*;

import java.util.*;

/** Applies semantic write/read authorization to provider-independent mutation plans. */
public final class MutationAuthorizer {
    private final MutationSchema schema;
    private final ISemanticAuthorizationPolicy policy;

    public MutationAuthorizer(MutationSchema schema, ISemanticAuthorizationPolicy policy) {
        this.schema = Objects.requireNonNull(schema);
        this.policy = Objects.requireNonNull(policy);
    }

    public MutationPlan authorize(MutationPlan plan) {
        Objects.requireNonNull(plan);
        plan.operations().forEach(this::authorize);
        return new MutationPlan(plan.operations().stream().map(this::withRowRules).toList());
    }

    public MutationBatchPlan authorize(MutationBatchPlan plan) {
        Objects.requireNonNull(plan);
        plan.operations().forEach(this::authorize);
        return new MutationBatchPlan(
                plan.operations().stream().map(this::withRowRules).toList(), plan.dependencies());
    }

    public SemanticMutationPlan authorize(SemanticMutationPlan plan) {
        Objects.requireNonNull(plan);
        for (var op : plan.operations()) {
            var entity = schema.getEntity(op.entity());
            require(
                    policy.getEntityAccess(entity.id(), AuthorizationOperation.WRITE),
                    "write entity '" + entity.name() + "'");
            // Mapped by name, so a new kind without a counterpart is refused with an error.
            requireKind(entity, MutationKind.valueOf(op.kind().name()));
            for (var field : op.fields()) {
                if (!entity.fields().containsKey(field.field()))
                    throw new IllegalStateException(
                            "Mutation field '"
                                    + field.field().value()
                                    + "' is not registered on '"
                                    + entity.name()
                                    + "'.");
                require(
                        policy.getFieldAccess(
                                entity.id(), field.field(), AuthorizationOperation.WRITE),
                        "write field '" + entity.name() + "." + field.field().value() + "'");
            }
            for (var field : op.conflictFields()) {
                if (!entity.fields().containsKey(field))
                    throw new IllegalStateException(
                            "Conflict field '"
                                    + field.value()
                                    + "' is not registered on '"
                                    + entity.name()
                                    + "'.");
                require(
                        policy.getFieldAccess(entity.id(), field, AuthorizationOperation.WRITE),
                        "write conflict field '" + entity.name() + "." + field.value() + "'");
            }
            for (var field : op.returnFields()) {
                if (!entity.fields().containsKey(field))
                    throw new IllegalStateException(
                            "Return field '"
                                    + field.value()
                                    + "' is not registered on '"
                                    + entity.name()
                                    + "'.");
                require(
                        policy.getFieldAccess(entity.id(), field, AuthorizationOperation.READ),
                        "read return field '" + entity.name() + "." + field.value() + "'");
            }
            validateFilter(op.filter(), entity);
        }
        // Always overwrite: row rules are authority and are never taken from the caller.
        var ruled =
                plan.operations().stream()
                        .map(
                                o ->
                                        new SemanticMutationPlan.SemanticMutationOperationPlan(
                                                o.operationId(),
                                                o.entity(),
                                                o.kind(),
                                                o.fields(),
                                                o.filter(),
                                                o.conflictFields(),
                                                o.returnFields(),
                                                o.effects(),
                                                rulesFor(
                                                        schema.getEntity(o.entity()),
                                                        o.kind() == SemanticMutationKind.CREATE,
                                                        o.kind() == SemanticMutationKind.DELETE,
                                                        o.filter(),
                                                        o.returnFields())))
                        .toList();
        return new SemanticMutationPlan(ruled, plan.dependencies(), plan.requiredSecurityInvariants());
    }

    private void authorize(MutationOperation op) {
        var entity = op.entity();
        require(
                policy.getEntityAccess(entity.id(), AuthorizationOperation.WRITE),
                "write entity '" + entity.name() + "'");
        requireKind(entity, op.kind());
        for (var field : op.fields()) {
            var fieldId =
                    entity.fields().entrySet().stream()
                            .filter(e -> Objects.equals(e.getValue(), field.column()))
                            .map(Map.Entry::getKey)
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new IllegalStateException(
                                                    "Mutation field column '"
                                                            + field.column().value()
                                                            + "' has no semantic field mapping on '"
                                                            + entity.name()
                                                            + "'."));
            require(
                    policy.getFieldAccess(entity.id(), fieldId, AuthorizationOperation.WRITE),
                    "write field '" + entity.name() + "." + fieldId.value() + "'");
        }
        if (op.returnFields() != null)
            for (var field : op.returnFields())
                require(
                        policy.getFieldAccess(entity.id(), field, AuthorizationOperation.READ),
                        "read return field '" + entity.name() + "." + field.value() + "'");
        validateFilter(op.filter(), entity);
    }

    private void requireKind(MutationEntitySchema entity, MutationKind kind) {
        if (!policy.canMutateEntity(entity.id(), kind))
            throw new SemanticAuthorizationException(
                    "Access denied for " + kind + " on entity '" + entity.name() + "'.");
    }

    private MutationOperation withRowRules(MutationOperation o) {
        return new MutationOperation(
                o.entity(),
                o.kind(),
                o.fields(),
                o.filter(),
                o.conflictColumns(),
                o.returnFields(),
                rulesFor(
                        o.entity(),
                        o.kind() == MutationKind.CREATE,
                        o.kind() == MutationKind.DELETE,
                        o.filter(),
                        o.returnFields()));
    }

    private MutationRowRules rulesFor(
            MutationEntitySchema entity,
            boolean isCreate,
            boolean isDelete,
            SemanticFilterExpression filter,
            List<FieldId> returnFields) {
        // Written values must satisfy the write rules. Read-only rules restrict existing rows, not new values.
        var values =
                isDelete
                        ? null
                        : and(
                                policy.getEntityAccess(entity.id(), AuthorizationOperation.WRITE).predicate(),
                                policy.getPredicate(entity.id(), AuthorizationOperation.WRITE));
        var target = new AuthorizationPredicate[1];
        var related = new TreeMap<Long, RelatedRowAuthorization>();
        if (!isCreate) {
            target[0] =
                    and(target[0], policy.getEntityAccess(entity.id(), AuthorizationOperation.WRITE).predicate());
            target[0] = and(target[0], policy.getPredicate(entity.id(), AuthorizationOperation.WRITE));
            // The filter and RETURNING read the changed rows, so the read rule applies as well.
            target[0] = and(target[0], policy.getPredicate(entity.id(), AuthorizationOperation.READ));
            if (returnFields != null)
                for (var field : returnFields)
                    target[0] =
                            and(target[0],
                                    policy.getFieldAccess(entity.id(), field, AuthorizationOperation.READ)
                                            .predicate());
        }
        collectRules(entity, null, filter, related, target);
        return new MutationRowRules(target[0], List.copyOf(related.values()), values);
    }

    private void collectRules(
            MutationEntitySchema entity,
            RelationshipId via,
            SemanticFilterExpression filter,
            TreeMap<Long, RelatedRowAuthorization> related,
            AuthorizationPredicate[] target) {
        if (filter instanceof SemanticFieldFilter f) {
            fieldRule(entity, via, f.field(), related, target);
        } else if (filter instanceof SemanticAndFilter a) {
            a.expressions().forEach(x -> collectRules(entity, via, x, related, target));
        } else if (filter instanceof SemanticOrFilter o) {
            o.expressions().forEach(x -> collectRules(entity, via, x, related, target));
        } else if (filter instanceof SemanticRelationshipFilter r) {
            var next = relatedRule(r.relationship(), related);
            collectRules(next, r.relationship(), r.predicate(), related, target);
        } else if (filter instanceof SemanticAggregateFilter a) {
            var next = relatedRule(a.relationship(), related);
            if (a.field() != null) fieldRule(next, a.relationship(), a.field(), related, target);
            collectRules(next, a.relationship(), a.predicate(), related, target);
        }
    }

    private MutationEntitySchema relatedRule(
            RelationshipId relationship, TreeMap<Long, RelatedRowAuthorization> related) {
        var next = schema.getEntity(schema.getRelationship(relationship).target());
        var access = policy.getEntityAccess(next.id(), AuthorizationOperation.READ);
        require(access, "read related entity '" + next.name() + "'");
        addRelated(
                related,
                relationship,
                and(access.predicate(), policy.getPredicate(next.id(), AuthorizationOperation.READ)));
        return next;
    }

    private void fieldRule(
            MutationEntitySchema entity,
            RelationshipId via,
            FieldId field,
            TreeMap<Long, RelatedRowAuthorization> related,
            AuthorizationPredicate[] target) {
        var rule = policy.getFieldAccess(entity.id(), field, AuthorizationOperation.READ).predicate();
        if (via != null) addRelated(related, via, rule);
        else target[0] = and(target[0], rule);
    }

    private static void addRelated(
            TreeMap<Long, RelatedRowAuthorization> related,
            RelationshipId relationship,
            AuthorizationPredicate rule) {
        var key = (long) relationship.value();
        var existing = related.get(key);
        related.put(
                key,
                new RelatedRowAuthorization(
                        relationship, existing == null ? rule : and(existing.predicate(), rule)));
    }

    private static AuthorizationPredicate and(AuthorizationPredicate left, AuthorizationPredicate right) {
        if (right == null || right.equals(left)) return left;
        return left == null ? right : AuthorizationPredicate.and(left, right);
    }

    private void validateFilter(SemanticFilterExpression filter, MutationEntitySchema entity) {
        if (filter == null) return;
        if (filter instanceof SemanticFieldFilter f) {
            require(
                    policy.getFieldAccess(entity.id(), f.field(), AuthorizationOperation.READ),
                    "filter on field '" + entity.name() + "." + f.field().value() + "'");
            return;
        }
        if (filter instanceof SemanticRelationshipFilter r) {
            require(
                    policy.getRelationshipAccess(
                            entity.id(), r.relationship(), AuthorizationOperation.READ),
                    "filter through relationship '" + r.relationship().value() + "'");
            var rel = schema.getRelationship(r.relationship());
            validateFilter(r.predicate(), schema.getEntity(rel.target()));
            return;
        }
        if (filter instanceof SemanticAggregateFilter a) {
            require(
                    policy.getRelationshipAccess(
                            entity.id(), a.relationship(), AuthorizationOperation.READ),
                    "aggregate filter through relationship '" + a.relationship().value() + "'");
            if (a.field() != null) {
                var rel = schema.getRelationship(a.relationship());
                require(
                        policy.getFieldAccess(rel.target(), a.field(), AuthorizationOperation.READ),
                        "aggregate filter field '" + a.field().value() + "'");
            }
            return;
        }
        if (filter instanceof SemanticAndFilter a) {
            a.expressions().forEach(x -> validateFilter(x, entity));
            return;
        }
        if (filter instanceof SemanticOrFilter o) {
            o.expressions().forEach(x -> validateFilter(x, entity));
            return;
        }
        throw new UnsupportedOperationException(
                "Mutation authorization does not support filter '"
                        + filter.getClass().getSimpleName()
                        + "'.");
    }

    private static void require(AuthorizationDecision decision, String resource) {
        if (!decision.isAllowed())
            throw new SemanticAuthorizationException("Access denied for " + resource + ".");
    }
}
