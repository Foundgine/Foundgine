using System.Text.RegularExpressions;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Security;

namespace Foundgine.Providers.Storage.Sql.Security;

/// <summary>
/// Structural conformance checks for a compiled SQL plan. These checks do not
/// prove arbitrary provider correctness; they verify that the SQL plan exposes
/// the concrete evidence required by the Foundgine security contract.
/// </summary>
public sealed record SqlSecurityConformanceResult(
    IReadOnlyList<string> Required,
    IReadOnlyList<string> Satisfied,
    IReadOnlyList<string> Violations)
{
    public bool IsSatisfied => Violations.Count == 0;

    public void EnsureSatisfied()
    {
        if (!IsSatisfied)
            throw new InvalidOperationException(
                "SQL security conformance failed: " + string.Join("; ", Violations));
    }
}

public static class SqlSecurityConformance
{
    public static SqlSecurityConformanceResult Verify(
        ExecutionIR ir,
        SqlPlan plan)
    {
        ArgumentNullException.ThrowIfNull(ir);
        ArgumentNullException.ThrowIfNull(plan);

        var required = ir.RequiredSecurityInvariants
            .Distinct(StringComparer.Ordinal)
            .OrderBy(x => x, StringComparer.Ordinal)
            .ToArray();
        var satisfied = new List<string>();
        var violations = new List<string>();
        var manifest = ExecutionManifest.From(ir);
        if (plan.Manifest is null || !string.Equals(plan.Manifest.Fingerprint, manifest.Fingerprint, StringComparison.Ordinal))
            violations.Add("execution.manifest is missing or does not match the authorized Execution IR.");
        VerifyManifestProjection(manifest, plan, violations);
        if (plan.OriginViolation() is { } origin)
            violations.Add(origin);

        foreach (var invariant in required)
        {
            if (!SecurityInvariantRegistry.Contains(invariant))
            {
                violations.Add($"Unknown security invariant '{invariant}'.");
                continue;
            }

            switch (invariant)
            {
                case SecurityInvariantIds.AuthorizationRequired:
                case SecurityInvariantIds.RuntimeAuthorization:
                    VerifyAuthorization(invariant, manifest, plan, satisfied, violations);
                    break;

                case SecurityInvariantIds.ParameterizedValues:
                    VerifyParameterizedValues(plan, satisfied, violations);
                    break;

                case SecurityInvariantIds.FieldVisibility:
                    VerifyFieldProjection(manifest, plan, satisfied, violations);
                    break;

                case SecurityInvariantIds.RelationshipVisibility:
                    VerifyRelationshipShape(ir, plan, satisfied, violations);
                    break;

                case SecurityInvariantIds.PlanCacheContextIsolation:
                    VerifyContextIsolation(ir, plan, satisfied, violations);
                    break;

                default:
                    // Mutation/evidence invariants require provider-specific
                    // execution contracts and are intentionally not inferred
                    // from ordinary query SQL.
                    violations.Add(
                        $"Invariant '{invariant}' requires a provider-specific conformance check and cannot be inferred from SqlPlan alone.");
                    break;
            }
        }

        return new SqlSecurityConformanceResult(required, satisfied, violations);
    }

    public static void EnsureSatisfied(ExecutionIR ir, SqlPlan plan) =>
        Verify(ir, plan).EnsureSatisfied();

    private static void VerifyAuthorization(
        string invariant,
        ExecutionManifest manifest,
        SqlPlan plan,
        ICollection<string> satisfied,
        ICollection<string> violations)
    {
        if (plan.Authorization is null || plan.Authorization.Count == 0)
        {
            violations.Add($"{invariant} requires at least one compiled authorization predicate.");
            return;
        }

        if (plan.Authorization.Count != plan.Authorization.Select(x => x.NodeId).Distinct().Count())
        {
            violations.Add($"{invariant} produced duplicate authorization predicates for the same execution node.");
            return;
        }

        // Authorization metadata must be a lossless lowering of the IR, not
        // merely a non-empty list supplied by the provider compiler.
        var expected = manifest.Nodes.Where(x => x.RowRule is not null)
            .ToDictionary(x => x.Id, x => x.RowRule!);
        var actual = plan.Authorization.ToDictionary(x => x.NodeId, x => x.Predicate);
        if (expected.Count != actual.Count || expected.Any(x =>
                !actual.TryGetValue(x.Key, out var predicate) || predicate != x.Value))
        {
            violations.Add($"{invariant} compiled authorization predicates do not exactly match the authorized Execution IR.");
            return;
        }

        if (invariant == SecurityInvariantIds.RuntimeAuthorization)
        {
            var authorizationParameters = plan.EffectiveParameters
                .Where(x => x.Name.StartsWith("auth", StringComparison.Ordinal))
                .ToArray();

            if (authorizationParameters.Length == 0 ||
                authorizationParameters.Any(x => string.IsNullOrWhiteSpace(x.ContextPath) && x.Value is null))
            {
                violations.Add(
                    "authorization.runtime requires authorization context values to remain bound parameters.");
                return;
            }
        }

        satisfied.Add(invariant);
    }

    private static void VerifyParameterizedValues(
        SqlPlan plan,
        ICollection<string> satisfied,
        ICollection<string> violations)
    {
        if (plan.EffectiveParameters is null)
        {
            violations.Add("execution.parameterized-values requires a parameter binding collection.");
            return;
        }

        // The compiler emits all semantic values through SqlParameterBinding.
        // A parameter may legitimately have a null ContextPath when it is a
        // literal or pagination value; the important invariant is that it has
        // a binding rather than being interpolated into SQL.
        if (plan.EffectiveParameters.Any(x => string.IsNullOrWhiteSpace(x.Name)))
        {
            violations.Add("execution.parameterized-values contains an unnamed parameter binding.");
            return;
        }

        satisfied.Add(SecurityInvariantIds.ParameterizedValues);
    }

    private static void VerifyFieldProjection(
        ExecutionManifest manifest,
        SqlPlan plan,
        ICollection<string> satisfied,
        ICollection<string> violations)
    {
        if (plan.Columns.Count == 0)
        {
            violations.Add("visibility.field requires an explicit SQL column projection.");
            return;
        }

        if (plan.Columns.Any(x => string.IsNullOrWhiteSpace(x.ColumnName)))
        {
            violations.Add("visibility.field contains an SQL projection without a mapped storage column.");
            return;
        }

        satisfied.Add(SecurityInvariantIds.FieldVisibility);
    }

    private static void VerifyManifestProjection(
        ExecutionManifest manifest, SqlPlan plan, ICollection<string> violations)
    {
        var expected = manifest.Nodes
            .SelectMany(node => node.Fields.Select(field => (node.Id, node.EntityId, Field: field)))
            .ToHashSet();
        var allColumns = plan.Columns
            .Select(column => (column.NodeId, column.EntityId, Field: column.FieldId)).ToHashSet();
        var ordinaryColumns = plan.Columns.Where(column => !column.IsCursor)
            .Select(column => (column.NodeId, column.EntityId, Field: column.FieldId)).ToHashSet();
        if (!expected.IsSubsetOf(allColumns) || !ordinaryColumns.IsSubsetOf(expected) ||
            allColumns.Count != plan.Columns.Count)
        {
            violations.Add(
                "execution.manifest SQL projection contains missing, duplicate or unauthorized fields.");
            return;
        }

        // Cursor columns are compiler-generated hidden values (including the implicit primary-key
        // tie-breaker, which is deliberately not part of the caller's projection). They must stay
        // marked as internal cursor columns and use the reserved alias namespace.
        if (plan.Columns.Where(x => x.IsCursor)
            .Any(x => !x.ResultName.StartsWith("__fg_cursor_", StringComparison.Ordinal)))
            violations.Add("execution.manifest contains a cursor value exposed outside the reserved hidden-column namespace.");
    }

    private static void VerifyRelationshipShape(
        ExecutionIR ir,
        SqlPlan plan,
        ICollection<string> satisfied,
        ICollection<string> violations)
    {
        var executionNodes = Flatten(ir.Root).ToArray();
        var projectedNodes = plan.Columns.Select(x => x.NodeId).Distinct().ToHashSet();

        if (executionNodes.Any(x => x.Children.Count > 0) && projectedNodes.Count == 0)
        {
            violations.Add("visibility.relationship requires an explicit projected execution shape.");
            return;
        }

        satisfied.Add(SecurityInvariantIds.RelationshipVisibility);
    }

    private static void VerifyContextIsolation(
        ExecutionIR ir,
        SqlPlan plan,
        ICollection<string> satisfied,
        ICollection<string> violations)
    {
        // A reusable plan carries context paths, never context values. This is a structural
        // check: without parsing the SQL it cannot detect a value written into CommandText as
        // a literal next to a placeholder that is also used.
        var bindings = plan.EffectiveParameters.Where(x => x.ContextPath is not null).ToArray();
        if (bindings.Any(x => x.Value is not null))
        {
            violations.Add(
                "planning.cache-context-isolation found a context value embedded in a plan parameter.");
            return;
        }

        if (bindings.Any(x => !Regex.IsMatch(plan.CommandText, "@" + Regex.Escape(x.Name) + "(?![A-Za-z0-9_])")))
        {
            violations.Add(
                "planning.cache-context-isolation found a context binding that CommandText does not use.");
            return;
        }

        var bound = bindings.Select(x => x.ContextPath!).ToHashSet(StringComparer.Ordinal);
        if (Flatten(ir.Root).SelectMany(x => ContextPaths(x.Authorization)).Any(x => !bound.Contains(x)))
        {
            violations.Add(
                "planning.cache-context-isolation found an authorization context value without a parameter binding.");
            return;
        }

        satisfied.Add(SecurityInvariantIds.PlanCacheContextIsolation);
    }

    private static IEnumerable<string> ContextPaths(AuthorizationPredicate? node)
    {
        if (node is null) yield break;
        if (node.Kind == AuthorizationPredicateKind.MemberAccess &&
            node.Left is { Kind: AuthorizationPredicateKind.ContextParameter } context)
            yield return context.Name + "." + node.Name;
        foreach (var path in ContextPaths(node.Left)) yield return path;
        foreach (var path in ContextPaths(node.Right)) yield return path;
    }

    private static IEnumerable<ExecutionIRNode> Flatten(ExecutionIRNode node)
    {
        yield return node;
        foreach (var child in node.Children)
        foreach (var nested in Flatten(child))
            yield return nested;
    }
}
