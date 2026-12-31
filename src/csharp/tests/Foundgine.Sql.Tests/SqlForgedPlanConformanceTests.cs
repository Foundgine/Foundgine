using System.Text.Json;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Security;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Providers.Storage.Sql.Query;
using Foundgine.Providers.Storage.Sql.Security;
using Xunit;

namespace Foundgine.Sql.Tests;

/// <summary>Runs the forged-plan cases shared with Java (src/conformance/sql-forged-plan-vectors.json).</summary>
public sealed class SqlForgedPlanConformanceTests
{
    private const string Vectors = "Foundgine.Sql.Tests.sql-forged-plan-vectors.json";
    private static readonly EntityId Customer = new(1);
    private static readonly FieldId Id = new(1);

    public static TheoryData<string, string> Cases()
    {
        using var stream = typeof(SqlForgedPlanConformanceTests).Assembly.GetManifestResourceStream(Vectors)!;
        using var document = JsonDocument.Parse(stream);
        var data = new TheoryData<string, string>();
        foreach (var item in document.RootElement.GetProperty("cases").EnumerateArray())
            data.Add(item.GetProperty("change").GetString()!, item.GetProperty("expected").GetString()!);
        return data;
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void Only_the_compilers_own_unchanged_plan_is_accepted(string change, string expected)
    {
        var (ir, compiled) = Compile();
        var plan = Apply(change, ir, compiled);
        var violations = SqlSecurityConformance.Verify(ir, plan).Violations;

        if (expected == "accepted")
        {
            Assert.Null(plan.OriginViolation());
            Assert.Empty(violations);
            plan.EnsureCompilerProduced();
            return;
        }

        var refused = Assert.Throws<InvalidOperationException>(plan.EnsureCompilerProduced);
        Assert.StartsWith(expected + ":", refused.Message, StringComparison.Ordinal);
        Assert.Contains(violations, x => x.StartsWith(expected + ":", StringComparison.Ordinal));
    }

    [Fact]
    public void A_compiled_plan_changed_with_a_record_copy_is_refused()
    {
        var (_, compiled) = Compile();
        var altered = compiled with { CommandText = "SELECT * FROM \"Customer\"" };

        Assert.StartsWith(SqlPlanRejectionCodes.Altered, altered.OriginViolation(), StringComparison.Ordinal);
        // Replacing the public seal as well does not restore the compiler's own seal.
        var resealed = altered with { IntegritySeal = new SqlPlan(altered.CommandText, altered.Columns).IntegritySeal };
        Assert.StartsWith(SqlPlanRejectionCodes.Altered, resealed.OriginViolation(), StringComparison.Ordinal);
    }

    private static SqlPlan Apply(string change, ExecutionIR ir, SqlPlan compiled)
    {
        switch (change)
        {
            case "none":
                return compiled;
            case "rebuild":
                return Rebuild(ir, compiled);
            case "command-text":
                return Rebuild(ir, compiled, commandText: "SELECT * FROM \"Customer\"");
            case "drop-authorization":
                return Rebuild(ir, compiled, authorization: []);
            case "add-parameter":
                return Rebuild(ir, compiled,
                    parameters: [.. compiled.EffectiveParameters, new SqlParameterBinding("extra", 1)]);
            case "mutate-collection-value":
                int[] ids = [1, 2];
                var plan = new SqlPlan(compiled.CommandText, compiled.Columns, [new SqlParameterBinding("ids", ids)])
                    .AsCompiled();
                Assert.Null(plan.OriginViolation());
                ids[1] = 3;
                return plan;
            default:
                throw new InvalidOperationException($"Unknown change '{change}'.");
        }
    }

    /// <summary>What a faulty or replaced compiler can do with the public API, including binding provenance.</summary>
    private static SqlPlan Rebuild(
        ExecutionIR ir,
        SqlPlan source,
        string? commandText = null,
        IReadOnlyList<SqlParameterBinding>? parameters = null,
        IReadOnlyList<SqlAuthorizationPredicate>? authorization = null)
    {
        var plan = new SqlPlan(commandText ?? source.CommandText, source.Columns,
            parameters ?? source.Parameters, source.Pagination, authorization ?? source.Authorization, source.Manifest);
        ExecutionIRBoundary.BindProviderPlan(ir, plan);
        return plan;
    }

    private static (ExecutionIR, SqlPlan) Compile()
    {
        ColumnMetadata[] columns = [new(new ColumnId(101), "Id"), new(new ColumnId(102), "TenantId")];
        var metadata = new MetadataRegistry();
        metadata.Register(new EntityMetadata(Customer, "Customer", columns, "Customer",
            [
                new FieldMetadata(Id, "Id", typeof(int), new ColumnReference(Customer, columns[0].Id)),
                new FieldMetadata(new FieldId(2), "TenantId", typeof(int), new ColumnReference(Customer, columns[1].Id))
            ],
            new ColumnReference(Customer, columns[0].Id)));
        var rule = AuthorizationPredicate.Equal(
            AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), "TenantId"),
            AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), "TenantId"));
        var ir = new ExecutionIR(
            new ExecutionIRNode(1, ExecutionOperation.Scan, Customer, [Id], null, null, [], null, rule),
            [SecurityInvariantIds.PlanCacheContextIsolation],
            new SemanticPlanAuthorizationBinding("test-contract", "test-authorization"));

        return (ir, new SqlCompiler(metadata).Compile(ir));
    }
}
