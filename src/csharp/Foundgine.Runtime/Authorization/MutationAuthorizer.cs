using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Mutation;
using Foundgine.Core.Semantic.Query;
using Foundgine.Core;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Planning.Mutation;

namespace Foundgine.Runtime.Authorization;

/// <summary>
/// Applies semantic write authorization to a provider-independent mutation
/// plan. It deliberately sits outside MutationPlanner so planning remains a
/// structural concern while policy remains a semantic concern.
/// </summary>
public sealed class MutationAuthorizer
{
    private readonly IMutationSchema _schema;
    private readonly ISemanticAuthorizationPolicy _policy;

    public MutationAuthorizer(IMutationSchema schema, ISemanticAuthorizationPolicy policy)
    {
        _schema = schema ?? throw new ArgumentNullException(nameof(schema));
        _policy = policy ?? throw new ArgumentNullException(nameof(policy));
    }

    public MutationPlan Authorize(MutationPlan plan)
    {
        ArgumentNullException.ThrowIfNull(plan);
        foreach (var operation in plan.Operations)
            Authorize(operation);
        return plan with { Operations = plan.Operations.Select(WithRowRules).ToArray() };
    }


    /// <summary>
    /// Authorizes the canonical semantic mutation plan directly. The authorized
    /// semantic representation is therefore the same representation that is
    /// subsequently lowered for execution; no independently reconstructed batch
    /// can become the execution source of truth.
    /// </summary>
    public SemanticMutationPlan Authorize(SemanticMutationPlan plan)
    {
        ArgumentNullException.ThrowIfNull(plan);

        foreach (var operation in plan.Operations)
        {
            var entity = _schema.GetEntity(operation.Entity);
            RequireAllowed(
                _policy.GetEntityAccess(entity.Id, AuthorizationOperation.Write),
                $"write entity '{entity.Name}'");
            // Mapped by name so that a new kind is refused until it is handled here.
            RequireKind(entity, operation.Kind switch
            {
                SemanticMutationKind.Create => MutationKind.Create,
                SemanticMutationKind.Update => MutationKind.Update,
                SemanticMutationKind.Delete => MutationKind.Delete,
                SemanticMutationKind.Upsert => MutationKind.Upsert,
                _ => throw new SemanticAuthorizationException("Unknown kind of change.")
            });

            foreach (var field in operation.Fields)
            {
                if (!entity.Fields.ContainsKey(field.Field))
                    throw new InvalidOperationException(
                        $"Mutation field '{field.Field.Value}' is not registered on '{entity.Name}'.");

                RequireAllowed(
                    _policy.GetFieldAccess(entity.Id, field.Field, AuthorizationOperation.Write),
                    $"write field '{entity.Name}.{field.Field.Value}'");
            }

            foreach (var field in operation.ConflictFields)
            {
                if (!entity.Fields.ContainsKey(field))
                    throw new InvalidOperationException(
                        $"Conflict field '{field.Value}' is not registered on '{entity.Name}'.");

                RequireAllowed(
                    _policy.GetFieldAccess(entity.Id, field, AuthorizationOperation.Write),
                    $"write conflict field '{entity.Name}.{field.Value}'");
            }

            foreach (var field in operation.ReturnFields)
            {
                if (!entity.Fields.ContainsKey(field))
                    throw new InvalidOperationException(
                        $"Return field '{field.Value}' is not registered on '{entity.Name}'.");

                RequireAllowed(
                    _policy.GetFieldAccess(entity.Id, field, AuthorizationOperation.Read),
                    $"read return field '{entity.Name}.{field.Value}'");
            }

            ValidateFilter(operation.Filter, entity);
        }

        // Always overwrite: row rules are authority and are never taken from the caller.
        return plan with
        {
            Operations = plan.Operations.Select(o => o with
            {
                RowRules = RulesFor(_schema.GetEntity(o.Entity), o.Kind == SemanticMutationKind.Create,
                    o.Kind == SemanticMutationKind.Delete,
                    o.Filter, o.ReturnFields)
            }).ToArray()
        };
    }

    public MutationBatchPlan Authorize(MutationBatchPlan plan)
    {
        ArgumentNullException.ThrowIfNull(plan);
        foreach (var operation in plan.Operations)
            Authorize(operation);
        return plan with { Operations = plan.Operations.Select(WithRowRules).ToArray() };
    }

    private void Authorize(MutationOperation operation)
    {
        var entity = operation.Entity;
        RequireAllowed(
            _policy.GetEntityAccess(entity.Id, AuthorizationOperation.Write),
            $"write entity '{entity.Name}'");
        RequireKind(entity, operation.Kind);

        foreach (var field in operation.Fields)
        {
            var fieldMapping = entity.Fields.FirstOrDefault(pair => pair.Value == field.Column);
            if (fieldMapping.Equals(default(KeyValuePair<FieldId, ColumnId?>)))
                throw new InvalidOperationException(
                    $"Mutation field column '{field.Column.Value}' has no semantic field mapping on '{entity.Name}'.");

            var fieldId = fieldMapping.Key;

            RequireAllowed(
                _policy.GetFieldAccess(entity.Id, fieldId, AuthorizationOperation.Write),
                $"write field '{entity.Name}.{fieldId.Value}'");
        }

        foreach (var fieldId in operation.ReturnFields ?? Array.Empty<FieldId>())
        {
            RequireAllowed(
                _policy.GetFieldAccess(entity.Id, fieldId, AuthorizationOperation.Read),
                $"read return field '{entity.Name}.{fieldId.Value}'");
        }

        ValidateFilter(operation.Filter, entity);
    }

    private void RequireKind(MutationEntitySchema entity, MutationKind kind)
    {
        if (!_policy.CanMutateEntity(entity.Id, kind))
            throw new SemanticAuthorizationException($"Access denied for {kind} on entity '{entity.Name}'.");
    }

    private MutationOperation WithRowRules(MutationOperation o) => o with
    {
        RowRules = RulesFor(o.Entity, o.Kind == MutationKind.Create, o.Kind == MutationKind.Delete, o.Filter,
            o.ReturnFields)
    };

    private MutationRowRules RulesFor(
        MutationEntitySchema entity,
        bool isCreate,
        bool isDelete,
        SemanticFilterExpression? filter,
        IReadOnlyList<FieldId>? returnFields)
    {
        // Written values must satisfy the write rules. Read-only rules restrict existing rows, not new values.
        var values = isDelete
            ? null
            : And(_policy.GetEntityAccess(entity.Id, AuthorizationOperation.Write).Predicate,
                _policy.GetPredicate(entity.Id, AuthorizationOperation.Write));
        AuthorizationPredicate? target = null;
        var related = new SortedDictionary<long, (RelationshipId Id, AuthorizationPredicate? Predicate)>();
        if (!isCreate)
        {
            target = And(target, _policy.GetEntityAccess(entity.Id, AuthorizationOperation.Write).Predicate);
            target = And(target, _policy.GetPredicate(entity.Id, AuthorizationOperation.Write));
            // The filter and RETURNING read the changed rows, so the read rule applies as well.
            target = And(target, _policy.GetPredicate(entity.Id, AuthorizationOperation.Read));
            foreach (var field in returnFields ?? [])
                target = And(target,
                    _policy.GetFieldAccess(entity.Id, field, AuthorizationOperation.Read).Predicate);
        }

        CollectRules(entity, null, filter, related, ref target);
        return new MutationRowRules(target,
            related.Values.Select(x => new RelatedRowAuthorization(x.Id, x.Predicate)).ToArray(), values);
    }

    private void CollectRules(
        MutationEntitySchema entity,
        RelationshipId? via,
        SemanticFilterExpression? filter,
        SortedDictionary<long, (RelationshipId Id, AuthorizationPredicate? Predicate)> related,
        ref AuthorizationPredicate? target)
    {
        switch (filter)
        {
            case SemanticFieldFilter field:
                FieldRule(entity, via, field.Field, related, ref target);
                break;
            case SemanticAndFilter and:
                foreach (var e in and.Expressions) CollectRules(entity, via, e, related, ref target);
                break;
            case SemanticOrFilter or:
                foreach (var e in or.Expressions) CollectRules(entity, via, e, related, ref target);
                break;
            case SemanticRelationshipFilter r:
            {
                var next = RelatedRule(r.Relationship, related);
                CollectRules(next, r.Relationship, r.Predicate, related, ref target);
                break;
            }
            case SemanticAggregateFilter a:
            {
                var next = RelatedRule(a.Relationship, related);
                if (a.Field is { } aggregated) FieldRule(next, a.Relationship, aggregated, related, ref target);
                CollectRules(next, a.Relationship, a.Predicate, related, ref target);
                break;
            }
        }
    }

    private MutationEntitySchema RelatedRule(
        RelationshipId relationship,
        SortedDictionary<long, (RelationshipId Id, AuthorizationPredicate? Predicate)> related)
    {
        var next = _schema.GetEntity(_schema.GetRelationship(relationship).Target);
        var access = _policy.GetEntityAccess(next.Id, AuthorizationOperation.Read);
        RequireAllowed(access, $"read related entity '{next.Name}'");
        AddRelated(related, relationship,
            And(access.Predicate, _policy.GetPredicate(next.Id, AuthorizationOperation.Read)));
        return next;
    }

    private void FieldRule(
        MutationEntitySchema entity,
        RelationshipId? via,
        FieldId field,
        SortedDictionary<long, (RelationshipId Id, AuthorizationPredicate? Predicate)> related,
        ref AuthorizationPredicate? target)
    {
        var rule = _policy.GetFieldAccess(entity.Id, field, AuthorizationOperation.Read).Predicate;
        if (via is { } relationship) AddRelated(related, relationship, rule);
        else target = And(target, rule);
    }

    private static void AddRelated(
        SortedDictionary<long, (RelationshipId Id, AuthorizationPredicate? Predicate)> related,
        RelationshipId relationship,
        AuthorizationPredicate? rule) =>
        related[(long)relationship.Value] = (relationship,
            related.TryGetValue((long)relationship.Value, out var existing) ? And(existing.Predicate, rule) : rule);

    private static AuthorizationPredicate? And(AuthorizationPredicate? left, AuthorizationPredicate? right) =>
        right is null || right == left ? left
        : left is null ? right
        : AuthorizationPredicate.And(left, right);

    private void ValidateFilter(SemanticFilterExpression? filter, MutationEntitySchema entity)
    {
        if (filter is null)
            return;

        switch (filter)
        {
            case SemanticFieldFilter field:
                RequireAllowed(
                    _policy.GetFieldAccess(entity.Id, field.Field, AuthorizationOperation.Read),
                    $"filter on field '{entity.Name}.{field.Field.Value}'");
                break;

            case SemanticRelationshipFilter relationship:
                RequireAllowed(
                    _policy.GetRelationshipAccess(entity.Id, relationship.Relationship, AuthorizationOperation.Read),
                    $"filter through relationship '{relationship.Relationship.Value}'");
                var relationshipSchema = _schema.GetRelationship(relationship.Relationship);
                ValidateFilter(relationship.Predicate, _schema.GetEntity(relationshipSchema.Target));
                break;

            case SemanticAggregateFilter aggregate:
                RequireAllowed(
                    _policy.GetRelationshipAccess(entity.Id, aggregate.Relationship, AuthorizationOperation.Read),
                    $"aggregate filter through relationship '{aggregate.Relationship.Value}'");
                if (aggregate.Field is { } aggregateField)
                {
                    var aggregateRelationshipSchema = _schema.GetRelationship(aggregate.Relationship);
                    RequireAllowed(
                        _policy.GetFieldAccess(aggregateRelationshipSchema.Target, aggregateField,
                            AuthorizationOperation.Read),
                        $"aggregate filter field '{aggregateField.Value}'");
                }

                break;

            case SemanticAndFilter and:
                foreach (var expression in and.Expressions)
                    ValidateFilter(expression, entity);
                break;

            case SemanticOrFilter or:
                foreach (var expression in or.Expressions)
                    ValidateFilter(expression, entity);
                break;

            default:
                throw new NotSupportedException(
                    $"Mutation authorization does not support filter '{filter.GetType().Name}'.");
        }
    }

    private static void RequireAllowed(AuthorizationDecision decision, string resource)
    {
        if (!decision.IsAllowed)
            throw new SemanticAuthorizationException($"Access denied for {resource}.");
    }
}
