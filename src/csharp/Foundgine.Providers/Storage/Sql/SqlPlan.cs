using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql.Mutation;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace Foundgine.Providers.Storage.Sql;

/// <summary>
/// Physical SQL representation of a provider-independent execution plan.
/// SQL exists only at this provider boundary.
/// </summary>
public sealed record SqlPlan(
    string CommandText,
    IReadOnlyList<SqlColumnBinding> Columns,
    IReadOnlyList<Foundgine.Providers.Storage.Sql.Query.SqlParameterBinding>? Parameters,
    SqlPaginationPlan? Pagination,
    IReadOnlyList<SqlAuthorizationPredicate>? Authorization,
    ExecutionManifest? Manifest) : ProviderPlan("sql")
{
    public SqlPlan(
        string commandText,
        IReadOnlyList<SqlColumnBinding> columns,
        IReadOnlyList<Foundgine.Providers.Storage.Sql.Query.SqlParameterBinding>? parameters = null,
        SqlPaginationPlan? pagination = null,
        IReadOnlyList<SqlAuthorizationPredicate>? authorization = null)
        : this(commandText, columns, parameters, pagination, authorization, null)
    {
    }

    public IReadOnlyList<Foundgine.Providers.Storage.Sql.Query.SqlParameterBinding> EffectiveParameters =>
        Parameters ?? [];

    /// <summary>Seal of the complete physical plan, captured when the plan is created.</summary>
    public string IntegritySeal { get; init; } = ComputeIntegritySeal(
        CommandText, Columns, Parameters, Pagination, Authorization, Manifest);

    /// <summary>
    /// The seal as <see cref="SqlCompiler"/> produced it. Only this assembly can set it, so a plan built through the
    /// public constructor never has one, and a copy changed with <c>with</c> no longer matches it.
    /// </summary>
    private string? CompilerSeal { get; init; }

    /// <summary>Records that the Foundgine SQL compiler produced this plan. Only the compiler calls this.</summary>
    internal SqlPlan AsCompiled() => this with { CompilerSeal = IntegritySeal };

    /// <summary>
    /// Returns null for a plan the Foundgine SQL compiler produced and nothing changed afterwards; otherwise the
    /// reason, starting with a code from <see cref="SqlPlanRejectionCodes"/>. This shows where the plan came from.
    /// It does not show that the compiler's SQL is correct.
    /// </summary>
    public string? OriginViolation()
    {
        if (CompilerSeal is null)
            return SqlPlanRejectionCodes.NotCompiled +
                   ": the SQL plan was not produced by the Foundgine SQL compiler.";
        var actual = ComputeIntegritySeal(CommandText, Columns, Parameters, Pagination, Authorization, Manifest);
        return string.Equals(CompilerSeal, actual, StringComparison.Ordinal)
            ? null
            : SqlPlanRejectionCodes.Altered + ": the SQL plan was changed after compilation.";
    }

    /// <summary>Refuses a plan that <see cref="OriginViolation"/> does not accept. Executors call this.</summary>
    public void EnsureCompilerProduced()
    {
        if (OriginViolation() is { } violation)
            throw new InvalidOperationException(violation);
    }

    /// <summary>Rejects post-compilation changes to SQL or its execution metadata.</summary>
    public void EnsureIntegrity()
    {
        var actual = ComputeIntegritySeal(CommandText, Columns, Parameters, Pagination, Authorization, Manifest);
        if (!CryptographicOperations.FixedTimeEquals(
                Encoding.ASCII.GetBytes(IntegritySeal), Encoding.ASCII.GetBytes(actual)))
            throw new InvalidOperationException(
                "The SQL provider plan was modified after compilation; dispatch was rejected.");
    }

    private static string ComputeIntegritySeal(
        string commandText,
        IReadOnlyList<SqlColumnBinding> columns,
        IReadOnlyList<Foundgine.Providers.Storage.Sql.Query.SqlParameterBinding>? parameters,
        SqlPaginationPlan? pagination,
        IReadOnlyList<SqlAuthorizationPredicate>? authorization,
        ExecutionManifest? manifest)
    {
        static string Part(object? value) => value is null ? "<null>" :
            Convert.ToString(value, CultureInfo.InvariantCulture) ?? "<null-string>";
        var canonical = new StringBuilder("foundgine-sql-plan-v1\n").Append(commandText).Append('\n');
        canonical.Append("MANIFEST|").Append(manifest?.Fingerprint ?? "<missing>").Append('\n');
        foreach (var c in columns)
            canonical.Append("C|").Append(c.ResultName).Append('|').Append(c.EntityId.Value).Append('|')
                .Append(c.FieldId.Value).Append('|').Append(c.ColumnName).Append('|').Append(c.NodeId)
                .Append('|').Append(c.IsCursor).Append('\n');
        foreach (var p in parameters ?? [])
            // The value is digested by content, so changing an element of a collection changes the seal.
            canonical.Append("P|").Append(p.Name).Append('|')
                .Append(MutationPlanSeal.Of(new object?[] { p.Value })).Append('|')
                .Append(Part(p.Source)).Append('|').Append(Part(p.ContextPath)).Append('|')
                .Append(Part(p.ClrType?.AssemblyQualifiedName)).Append('\n');
        if (pagination is not null)
        {
            canonical.Append("PAGE|").Append(pagination.First).Append('|').Append(Part(pagination.After)).Append('\n');
            foreach (var c in pagination.CursorValues)
                canonical.Append("CURSOR|").Append(c.ResultName).Append('|').Append(c.EntityId.Value)
                    .Append('|').Append(c.FieldId.Value).Append('|').Append(c.ClrType.AssemblyQualifiedName)
                    .Append('|').Append(c.Direction).Append('\n');
        }
        foreach (var a in authorization ?? [])
            canonical.Append("AUTH|").Append(a.NodeId).Append('|').Append(a.Predicate).Append('\n');
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(canonical.ToString())));
    }
}

/// <summary>Why a SQL read plan was refused. The Java provider uses the same codes.</summary>
public static class SqlPlanRejectionCodes
{
    public const string NotCompiled = "sql.plan.not-compiled";
    public const string Altered = "sql.plan.altered";
}

public sealed record SqlColumnBinding(
    string ResultName,
    EntityId EntityId,
    FieldId FieldId,
    string ColumnName,
    int NodeId,
    bool IsCursor = false);

/// <summary>
/// Forward keyset pagination metadata. CursorValues describes the exact
/// semantic ordering tuple used by the SQL seek predicate.
/// </summary>
public sealed record SqlPaginationPlan(
    int First,
    IReadOnlyList<SqlCursorBinding> CursorValues,
    string? After);

public sealed record SqlCursorBinding(
    string ResultName,
    EntityId EntityId,
    FieldId FieldId,
    Type ClrType,
    SemanticSortDirection Direction);

/// <summary>
/// Authorization predicates carried into the SQL provider plan. The predicate
/// remains provider-independent here; SQL lowering can bind its members and
/// context values without retaining an expression tree or delegate.
/// </summary>
public sealed record SqlAuthorizationPredicate(
    int NodeId,
    AuthorizationPredicate Predicate);
