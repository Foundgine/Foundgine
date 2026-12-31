using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Security;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Providers.Storage.Sql.Security;
using Xunit;

namespace Foundgine.E2E.Tests.Security;

/// <summary>A reusable SQL plan must carry context paths, never context values.</summary>
public sealed class SqlContextIsolationTests
{
    private static readonly EntityId Customer = new(1);
    private static readonly FieldId Id = new(1);

    [Fact]
    public void A_compiled_plan_is_accepted()
    {
        var (ir, plan) = Compile();

        Assert.True(SqlSecurityConformance.Verify(ir, plan).IsSatisfied);
    }

    [Fact]
    public void A_dropped_context_binding_is_rejected()
    {
        var (ir, plan) = Compile();

        Rejects(ir, plan with { Parameters = plan.EffectiveParameters.Skip(1).ToArray() });
    }

    [Fact]
    public void A_literal_in_place_of_a_placeholder_is_rejected()
    {
        var (ir, plan) = Compile();
        var name = plan.EffectiveParameters[0].Name;

        Rejects(ir, plan with { CommandText = plan.CommandText.Replace("@" + name, "7") });
    }

    [Fact]
    public void A_stored_context_value_is_rejected_even_when_the_sql_does_not_show_it()
    {
        var (ir, plan) = Compile();

        Rejects(ir, plan with { Parameters = plan.EffectiveParameters.Select(x => x with { Value = 7 }).ToArray() });
    }

    private static void Rejects(ExecutionIR ir, SqlPlan plan) =>
        Assert.Contains(SqlSecurityConformance.Verify(ir, plan).Violations,
            x => x.Contains("cache-context-isolation", StringComparison.Ordinal));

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
        var ir = Foundgine.Testing.ExecutionIRTestFactory.Create(
            new ExecutionIRNode(1, ExecutionOperation.Scan, Customer, [Id], null, null, [], null, rule),
            [SecurityInvariantIds.PlanCacheContextIsolation]);

        return (ir, new SqlCompiler(metadata).Compile(ir));
    }
}
