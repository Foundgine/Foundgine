using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Query;

namespace Foundgine.Providers.Storage.InMemory;

/// <summary>
/// Says what the in-memory engine will do with an <see cref="InMemoryPlan"/> or a mutation batch. It reports the
/// engine's behavior, not the plan's intent: a filter the engine ignores is not reported. Data is addressed by ids,
/// so a storage binding names objects and columns with <see cref="ObjectName"/> and <see cref="ColumnName"/>.
/// </summary>
public sealed class InMemoryAccessInspector(IMetadataProvider metadata) : IWriteArtifactInspector
{
    public string Dialect => "in-memory";

    public static string ObjectName(EntityId id) => "entity:" + id.Value.ToString(CultureInfo.InvariantCulture);
    public static string ColumnName(FieldId id) => "field:" + id.Value.ToString(CultureInfo.InvariantCulture);

    public ArtifactInspection Inspect(object artifact)
    {
        if (artifact is not InMemoryPlan plan) return ArtifactInspection.Unprovable("in-memory.artifact");
        var scopes = new List<AccessScope>();
        var outputs = new List<AccessOutput>();
        var reason = Visit(plan.IR.Root, null, scopes, outputs);
        return reason is null
            ? new ArtifactInspection(new AccessDescription("read",
                scopes.Select(x => x.Object).Distinct(StringComparer.Ordinal).ToArray(), [], scopes, outputs,
                Page(plan.IR.Root.QueryOptions?.Limit), Page(plan.IR.Root.QueryOptions?.Offset)), null)
            : ArtifactInspection.Unprovable(reason);
    }

    private string? Visit(ExecutionIRNode node, ExecutionIRNode? parent, List<AccessScope> scopes,
        List<AccessOutput> outputs)
    {
        if (scopes.Count >= 64) return "in-memory.too-large";
        var join = AccessJoin.Root;
        string? parentColumn = null, childColumn = null;
        if (parent is not null)
        {
            if (node.ViaRelationship is not { } id || node.ViaConnection is not null) return "in-memory.traversal";
            var relationship = metadata.GetRelationship(id);
            if (relationship.Source != parent.EntityId || relationship.Target != node.EntityId)
                return "in-memory.traversal";
            // The engine combines parent and child rows, so a parent without a child row is dropped.
            join = AccessJoin.Inner;
            parentColumn = ColumnName(Field(relationship.Source, relationship.SourceKey.ColumnId));
            childColumn = ColumnName(Field(relationship.Target, relationship.TargetKey.ColumnId));
        }

        var parts = new List<AccessPredicate>();
        var ordered = new List<AccessOrder>();
        if (node.Authorization is not null)
        {
            if (Rule(node.Authorization, node.Id, node.EntityId, 0) is not { } rule) return "in-memory.row-rule";
            parts.Add(rule);
        }

        // Only the root's query options are applied by the engine.
        if (parent is null && node.QueryOptions is { } options)
        {
            if (options.Filter is not null)
            {
                if (Filter(options.Filter, node.Id, 0) is not { } filter) return "in-memory.filter";
                parts.Add(filter);
            }

            // The engine sorts by root fields and does not apply a cursor.
            if (options.After is not null) return "in-memory.cursor";
            ordered.AddRange(options.EffectiveOrder.Where(x => x.IsRootField).Select(x =>
                new AccessOrder(ColumnName(x.Field), x.Direction == SemanticSortDirection.Desc)));
        }

        scopes.Add(new AccessScope(node.Id, parent?.Id, ObjectName(node.EntityId), join, parentColumn, childColumn,
            And(parts), ordered));
        outputs.AddRange(node.Fields.Select(f => new AccessOutput(
            node.Id.ToString(CultureInfo.InvariantCulture) + ":" + ColumnName(f), node.Id, ColumnName(f))));
        foreach (var child in node.Children)
            if (Visit(child, node, scopes, outputs) is { } reason)
                return reason;
        return null;
    }

    private static AccessOperand? Page(int? value) =>
        value is null ? null : new AccessOperand("value", 0, AccessValue.Encode(value));

    public WriteInspection InspectWrite(object artifact)
    {
        if (artifact is not ExecutionMutationIR ir || ir.Operations.Count > 64) return Unproven("in-memory.artifact");
        var steps = new List<WriteStep>();
        for (var i = 0; i < ir.Operations.Count; i++)
        {
            var op = ir.Operations[i];
            var entity = metadata.GetEntity(op.Entity.Id);

            var assignments = new List<WriteAssignment>();
            foreach (var field in op.Fields)
            {
                AccessOperand value;
                if (field.Source is { } source)
                {
                    if (source.SourceOperationIndex < 0 || source.SourceOperationIndex >= i)
                        return Unproven("in-memory.result-reference");
                    value = new("result", source.SourceOperationIndex, ColumnName(source.SourceField));
                }
                else value = new("value", 0, AccessValue.Encode(field.Value));

                assignments.Add(new(ColumnName(Field(op.Entity.Id, field.Column)), value));
            }

            var conflicts = op.Kind != MutationKind.Upsert
                ? []
                : (op.ConflictColumns ?? (entity.PrimaryKey is { } key ? [key.ColumnId] : []))
                .Select(x => ColumnName(Field(op.Entity.Id, x))).ToArray();
            var onConflict = op.Kind == MutationKind.Upsert
                ? assignments.Where(x => !conflicts.Contains(x.Column)).ToArray()
                : [];

            // Mirrors the engine: creates are unconditional, and an upsert applies its target rule but no filter.
            var parts = new List<AccessPredicate>();
            var target = op.RowRules?.Target;
            if (target is not null && op.Kind != MutationKind.Create)
            {
                if (Rule(target, i, op.Entity.Id, 0) is not { } rule) return Unproven("in-memory.row-rule");
                parts.Add(rule);
            }

            if (op.Kind is MutationKind.Update or MutationKind.Delete)
            {
                if (op.Filter is null || Filter(op.Filter, i, 0) is not { } filter)
                    return Unproven("in-memory.filter");
                parts.Add(filter);
            }

            AccessPredicate? newValues = null;
            if (op.RowRules?.Values is { } values)
            {
                // An update checks only the parts that read an assigned column. Every other part must already
                // limit the changed rows.
                if (op.Kind == MutationKind.Update)
                {
                    var assigned = entity.EffectiveFields
                        .Where(f => f.Column is { } c && op.Fields.Any(x => x.Column == c.ColumnId))
                        .Select(f => f.Name).ToHashSet(StringComparer.Ordinal);
                    var held = Conjuncts(target).ToHashSet();
                    if (Conjuncts(values).Any(x => !Reads(x, assigned) && !held.Contains(x)))
                        return Unproven("in-memory.new-value-rule-skipped");
                }

                if ((newValues = Rule(values, i, op.Entity.Id, 0)) is null) return Unproven("in-memory.row-rule");
            }

            steps.Add(new WriteStep(op.Kind.ToString().ToLowerInvariant(), ObjectName(op.Entity.Id), assignments,
                onConflict, And(parts), newValues, conflicts,
                (op.ReturnFields ?? []).Select(ColumnName).ToArray()));
        }

        // A batch is published only when every operation succeeded.
        return new WriteInspection(new WriteDescription(true,
            steps.Select(x => x.Object).Distinct(StringComparer.Ordinal).ToArray(), [], steps), null);
    }

    public ArtifactDigest Digest(object artifact)
    {
        var text = new Canonical();
        switch (artifact)
        {
            case InMemoryPlan plan:
                text.Add("read").Add(plan.IR.AuthorizationBinding.ContractFingerprint)
                    .Add(plan.IR.AuthorizationBinding.AuthorizationFingerprint);
                text.Node(plan.IR.Root, 0);
                break;
            case ExecutionMutationIR ir:
                text.Add("write");
                foreach (var op in ir.Operations) text.Operation(op);
                foreach (var d in ir.Dependencies)
                    text.Add(d.SourceOperationIndex).Add(d.TargetOperationIndex).Add(d.SourceField.Value)
                        .Add(d.TargetColumn.Value);
                break;
            default:
                throw new ArgumentException("Not an in-memory artifact.", nameof(artifact));
        }

        return new ArtifactDigest(Hash(text.Structure), Hash(text.Parameters));
    }

    private static string Hash(StringBuilder b) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(b.ToString()))).ToLowerInvariant();

    private static WriteInspection Unproven(string reason) => new(null, reason);

    private FieldId Field(EntityId entity, ColumnId column) =>
        metadata.GetEntity(entity).EffectiveFields.First(x => x.Column is { } c && c.ColumnId == column).Id;

    private static AccessPredicate? And(List<AccessPredicate> parts) =>
        parts.Count switch { 0 => null, 1 => parts[0], _ => new AccessPredicate("and", parts) };

    private AccessPredicate? Rule(AuthorizationPredicate p, int node, EntityId entity, int depth)
    {
        if (depth > 32) return null;
        switch (p.Kind)
        {
            case AuthorizationPredicateKind.And or AuthorizationPredicateKind.Or:
                var left = p.Left is null ? null : Rule(p.Left, node, entity, depth + 1);
                var right = p.Right is null ? null : Rule(p.Right, node, entity, depth + 1);
                return left is null || right is null
                    ? null
                    : new(p.Kind == AuthorizationPredicateKind.And ? "and" : "or", [left, right]);
            case AuthorizationPredicateKind.Not:
                return p.Left is not null && Rule(p.Left, node, entity, depth + 1) is { } inner
                    ? new("not", [inner])
                    : null;
            case AuthorizationPredicateKind.Equal or AuthorizationPredicateKind.NotEqual:
                var a = Operand(p.Left, node, entity);
                var b = Operand(p.Right, node, entity);
                return a is null || b is null
                    ? null
                    : new(p.Kind == AuthorizationPredicateKind.Equal ? "eq" : "neq", [], a, b);
            default:
                return null;
        }
    }

    private AccessOperand? Operand(AuthorizationPredicate? p, int node, EntityId entity)
    {
        if (p?.Kind == AuthorizationPredicateKind.Constant) return new("value", 0, AccessValue.Encode(p.Value));
        if (p is not { Kind: AuthorizationPredicateKind.MemberAccess, Left: { } owner }) return null;
        if (owner.Kind == AuthorizationPredicateKind.ContextParameter)
            return new("context", 0, owner.Name + "." + p.Name);
        if (owner.Kind != AuthorizationPredicateKind.ResourceParameter) return null;
        var field = metadata.GetEntity(entity).EffectiveFields.FirstOrDefault(x => x.Name == p.Name);
        return field is null ? null : new("column", node, ColumnName(field.Id));
    }

    private static AccessPredicate? Filter(SemanticFilterExpression filter, int node, int depth)
    {
        if (depth > 32) return null;
        switch (filter)
        {
            case SemanticFieldFilter f:
                return new(f.Operator.ToString().ToLowerInvariant(), [],
                    new("column", node, ColumnName(f.Field)), new("value", 0, AccessValue.Encode(f.Value)));
            case SemanticAndFilter and:
                return Group("and", and.Expressions, node, depth);
            case SemanticOrFilter or:
                return Group("or", or.Expressions, node, depth);
            default:
                return null;
        }
    }

    private static AccessPredicate? Group(string kind, IReadOnlyList<SemanticFilterExpression> filters, int node,
        int depth)
    {
        var parts = filters.Select(x => Filter(x, node, depth + 1)).ToArray();
        return parts.Any(x => x is null) ? null : new AccessPredicate(kind, parts!);
    }

    private static IEnumerable<AuthorizationPredicate> Conjuncts(AuthorizationPredicate? p) =>
        p is null ? []
        : p.Kind == AuthorizationPredicateKind.And ? Conjuncts(p.Left).Concat(Conjuncts(p.Right))
        : [p];

    private static bool Reads(AuthorizationPredicate? p, IReadOnlySet<string> names) =>
        p is not null &&
        (p is { Kind: AuthorizationPredicateKind.MemberAccess, Left.Kind: AuthorizationPredicateKind.ResourceParameter }
            ? names.Contains(p.Name!)
            : Reads(p.Left, names) || Reads(p.Right, names));

    // Everything the engine reads, length-prefixed. Values go into their own digest as well.
    private sealed class Canonical
    {
        public StringBuilder Structure { get; } = new();
        public StringBuilder Parameters { get; } = new();

        public Canonical Add(object? value)
        {
            var s = Convert.ToString(value, CultureInfo.InvariantCulture);
            // Convert.ToString gives "" for a null object, so null is marked separately.
            if (value is null) Structure.Append("-;");
            else Structure.Append(s!.Length).Append(':').Append(s);
            return this;
        }

        private void Value(object? value)
        {
            var s = AccessValue.Encode(value);
            Add(s);
            Parameters.Append(s.Length).Append(':').Append(s);
        }

        public void Node(ExecutionIRNode n, int depth)
        {
            if (depth > 32) throw new InvalidOperationException("The plan is too deep.");
            Add("node").Add(n.Id).Add(n.EntityId.Value).Add(n.ViaRelationship?.Value).Add(n.ViaConnection?.Value);
            foreach (var f in n.Fields) Add(f.Value);
            Rule(n.Authorization, 0);
            if (n.QueryOptions is { } o)
            {
                Add("options").Add(o.After);
                Filter(o.Filter, 0);
                foreach (var t in o.EffectiveOrder)
                {
                    Add("order").Add(t.Field.Value).Add(t.Direction).Add(t.Aggregate);
                    foreach (var hop in t.EffectivePath) Add(hop.Value);
                }

                Value(o.Limit);
                Value(o.Offset);
            }

            foreach (var child in n.Children) Node(child, depth + 1);
            Add("end");
        }

        public void Operation(MutationOperation op)
        {
            Add("op").Add(op.Kind).Add(op.Entity.Id.Value);
            foreach (var f in op.Fields)
            {
                Add(f.Column.Value).Add(f.Source?.SourceOperationIndex).Add(f.Source?.SourceField.Value);
                Value(f.Value);
            }

            Add("conflict").Add(op.ConflictColumns is null);
            foreach (var c in op.ConflictColumns ?? []) Add(c.Value);
            Add("return");
            foreach (var f in op.ReturnFields ?? []) Add(f.Value);
            Filter(op.Filter, 0);
            Rule(op.RowRules?.Target, 0);
            Rule(op.RowRules?.Values, 0);
            foreach (var r in op.RowRules?.Related ?? [])
            {
                Add("related").Add(r.Relationship.Value);
                Rule(r.Predicate, 0);
            }
        }

        private void Rule(AuthorizationPredicate? p, int depth)
        {
            if (p is null)
            {
                Add(null);
                return;
            }

            if (depth > 32) throw new InvalidOperationException("The row rule is too deep.");
            Add(p.Kind).Add(p.Name);
            Value(p.Value);
            Rule(p.Left, depth + 1);
            Rule(p.Right, depth + 1);
        }

        private void Filter(SemanticFilterExpression? filter, int depth)
        {
            if (depth > 32) throw new InvalidOperationException("The filter is too deep.");
            switch (filter)
            {
                case null:
                    Add(null);
                    break;
                case SemanticFieldFilter f:
                    Add("field").Add(f.Field.Value).Add(f.Operator);
                    Value(f.Value);
                    break;
                case SemanticAndFilter and:
                    Add("and").Add(and.Expressions.Count);
                    foreach (var x in and.Expressions) Filter(x, depth + 1);
                    break;
                case SemanticOrFilter or:
                    Add("or").Add(or.Expressions.Count);
                    foreach (var x in or.Expressions) Filter(x, depth + 1);
                    break;
                default:
                    throw new NotSupportedException("The in-memory engine cannot apply this filter.");
            }
        }
    }
}
